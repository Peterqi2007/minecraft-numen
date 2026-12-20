package com.dwinovo.numen.api.course;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 固定成就主题的纯规则：计分、阈值、候选资格、层级优先/回退、停滞与换题后的默认目录轮转。
 * 权威进度由调用方以 {@code done} 谓词给出（服务端读 {@code AdvancementProgress.isDone()}）。
 */
public final class CourseFlow {

    private CourseFlow() {}

    /** 预设的有效阈值上限；有效阈值 = min(PRESET_THRESHOLD, 主题剩余未完成可见成就总分)。 */
    public static final int PRESET_THRESHOLD = 15;
    /** 同一主题访问周期内失败标记达到这个数就换题。 */
    public static final int MAX_FAILED_MILESTONES = 3;
    /** 连续多少个完整 run 没有新增积分就记为一次停滞/失败标记。 */
    public static final int STAGNANT_RUNS_TO_FAIL = 15;

    public static final int SCORE_TASK = 1;
    public static final int SCORE_GOAL = 3;
    public static final int SCORE_CHALLENGE = 10;

    /** display.frame 的分数映射；根节点也按自己的 frame 计分，没有特殊加分。 */
    public static int scoreForFrame(String frameName) {
        if (frameName == null) {
            return 0;
        }
        return switch (frameName.toLowerCase(java.util.Locale.ROOT)) {
            case "task" -> SCORE_TASK;
            case "goal" -> SCORE_GOAL;
            case "challenge" -> SCORE_CHALLENGE;
            default -> 0;
        };
    }

    /** 进入主题时冻结的有效阈值；剩余总分为 0（或没有可计分可见成就）时返回 0，调用方跳过该主题。 */
    public static int effectiveThreshold(CourseTree tree, String themeId, Predicate<String> done) {
        return Math.min(PRESET_THRESHOLD, tree.remainingScore(themeId, done));
    }

    /**
     * 一次权威扫描的结果：本轮新计分的可见里程碑（按主题前序）、新增积分、剩余可得分与主题是否全部完成。
     * 已在 accounted（已计分或基线/非监听期间已完成）里的节点不再计分。
     */
    public record Gain(List<String> newlyScored, int gained, int remainingScore, boolean allDone) {}

    public static Gain settle(CourseTree tree, String themeId, Predicate<String> done, Set<String> accounted) {
        List<String> newly = new ArrayList<>();
        int gained = 0;
        int remaining = 0;
        for (String id : tree.visibleInTheme(themeId)) {
            boolean isDone = done.test(id);
            if (!isDone) {
                remaining += tree.scoreOf(id);
            }
            boolean known = accounted != null && accounted.contains(id);
            if (isDone && !known) {
                newly.add(id);
                gained += tree.scoreOf(id);
            }
        }
        return new Gain(List.copyOf(newly), gained, remaining, remaining == 0);
    }

    public enum Reason {
        /** 进入新主题时从全主题选初始目标。 */
        INITIAL,
        /** 当前目标完成后：派生节点最近层级优先，否则回退到全主题合格候选。 */
        TARGET_DONE,
        /** 停滞/失败切换：全主题合格候选，排除失败标记。 */
        STAGNATION
    }

    /**
     * 候选元数据。
     * level 的含义：INITIAL/STAGNATION 与 TARGET_DONE 的 fallback 为距主题根的深度；
     * TARGET_DONE 的 descendant 为距刚完成目标的边距离。
     * relation：theme / descendant / fallback / other。
     */
    public record Candidate(String id, int score, int level, String relation) {}

    /** 所有祖先节点（沿 parent 链到主题根）都已完成；节点的祖先可以包含不可见的技术型节点。 */
    public static boolean ancestorsDone(CourseTree tree, String id, Predicate<String> done) {
        for (String ancestor : tree.ancestors(id)) {
            if (!done.test(ancestor)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 候选资格：仍在主题可见树中、未完成、所有祖先均完成、积分 + 自身分数不超过冻结阈值、不在失败标记中。
     * 结果按主题可见节点前序排列；没有任何合格候选时返回空表。
     */
    public static List<Candidate> candidates(CourseTree tree, String themeId, String anchorId, Reason reason,
                                             Set<String> failed, Predicate<String> done, int score, int threshold) {
        List<String> visible = tree.visibleInTheme(themeId);
        String anchor = anchorId == null ? "" : anchorId;
        Map<String, Integer> descendantLevel = new HashMap<>();
        int nearestLevel = Integer.MAX_VALUE;
        if (reason == Reason.TARGET_DONE && !anchor.isBlank()) {
            for (CourseTree.Descendant d : tree.visibleDescendants(themeId, anchor)) {
                descendantLevel.put(d.id(), d.level());
            }
        }
        List<Candidate> qualified = new ArrayList<>();
        for (String id : visible) {
            if (done.test(id)) {
                continue;
            }
            if (failed != null && failed.contains(id)) {
                continue;
            }
            int own = tree.scoreOf(id);
            if (score + own > threshold) {
                continue;
            }
            if (!ancestorsDone(tree, id, done)) {
                continue;
            }
            if (reason == Reason.TARGET_DONE && descendantLevel.containsKey(id)) {
                nearestLevel = Math.min(nearestLevel, descendantLevel.get(id));
            }
            qualified.add(new Candidate(id, own, tree.depthInTheme(themeId, id), relationOf(reason, "")));
        }
        if (reason == Reason.TARGET_DONE) {
            if (nearestLevel != Integer.MAX_VALUE) {
                List<Candidate> nearest = new ArrayList<>();
                for (Candidate c : qualified) {
                    Integer level = descendantLevel.get(c.id());
                    if (level != null && level == nearestLevel) {
                        nearest.add(new Candidate(c.id(), c.score(), level, "descendant"));
                    }
                }
                return List.copyOf(nearest);
            }
            List<Candidate> fallback = new ArrayList<>();
            for (Candidate c : qualified) {
                fallback.add(new Candidate(c.id(), c.score(), c.level(), "fallback"));
            }
            return List.copyOf(fallback);
        }
        String relation = relationOf(reason, "");
        List<Candidate> out = new ArrayList<>();
        for (Candidate c : qualified) {
            out.add(new Candidate(c.id(), c.score(), c.level(), relation));
        }
        return List.copyOf(out);
    }

    private static String relationOf(Reason reason, String fallback) {
        return switch (reason) {
            case INITIAL -> "theme";
            case TARGET_DONE -> fallback;
            case STAGNATION -> "other";
        };
    }

    /** 所有候选（或任一筛选）中按 id 查一个；不在返回 null。 */
    public static Candidate find(List<Candidate> candidates, String id) {
        if (candidates == null || id == null) {
            return null;
        }
        for (Candidate c : candidates) {
            if (c.id().equals(id)) {
                return c;
            }
        }
        return null;
    }

    /**
     * Q9 默认换题：从当前主题在目录中的下一个位置向后扫描、回绕，跳过当前主题与不合格主题；
     * 当前主题不在目录中时从目录开头开始。目录通常为内置成就主题（根 ID 字典序）→ builtin:building → 自定义主题。
     */
    public static String pickNextTheme(List<CourseTheme> catalog, String currentThemeId, Predicate<CourseTheme> qualified) {
        if (catalog == null || catalog.isEmpty()) {
            return "";
        }
        int n = catalog.size();
        int current = -1;
        for (int i = 0; i < n; i++) {
            if (catalog.get(i).id.equals(currentThemeId)) {
                current = i;
                break;
            }
        }
        for (int step = 1; step <= n; step++) {
            int idx = current < 0 ? step - 1 : (current + step) % n;
            if (current < 0 && step > n) {
                break;
            }
            CourseTheme t = catalog.get(idx);
            if (t.id.equals(currentThemeId)) {
                continue;
            }
            if (qualified.test(t)) {
                return t.id;
            }
        }
        return "";
    }

    /** 失败标记集合去重后的大小；超过上限即换题。 */
    public static int failedCount(List<String> failed) {
        return failed == null ? 0 : new LinkedHashSet<>(failed).size();
    }
}
