package com.dwinovo.numen.api.course;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseFlowTest {

    private static final String THEME = "minecraft:story/root";

    /**
     * root(goal 3)
     * ├─ goal_b(goal 3)                 level 1
     * ├─ invisible_mid(不可见)           level 1
     * │  └─ challenge_c(challenge 10)   level 2
     * └─ task_a(task 1)                 level 1
     *    ├─ task_d(task 1)              level 2
     *    └─ goal_e(goal 3)              level 2
     */
    private static CourseTree tree() {
        return new CourseTree(List.of(
                new CourseTree.Node(THEME, "", 3, true),
                new CourseTree.Node("minecraft:story/goal_b", THEME, 3, true),
                new CourseTree.Node("minecraft:story/invisible_mid", THEME, 0, false),
                new CourseTree.Node("minecraft:story/challenge_c", "minecraft:story/invisible_mid", 10, true),
                new CourseTree.Node("minecraft:story/task_a", THEME, 1, true),
                new CourseTree.Node("minecraft:story/task_d", "minecraft:story/task_a", 1, true),
                new CourseTree.Node("minecraft:story/goal_e", "minecraft:story/task_a", 3, true),
                new CourseTree.Node("other:root", "", 3, true),
                new CourseTree.Node("other:child", "other:root", 1, true)));
    }

    private static Set<String> ids(String... ids) {
        return new LinkedHashSet<>(List.of(ids));
    }

    private static Predicate<String> done(Set<String> done) {
        return done::contains;
    }

    @Test
    void framesMapToTheFixedScoresAndRootIsNotSpecial() {
        assertEquals(1, CourseFlow.scoreForFrame("task"));
        assertEquals(3, CourseFlow.scoreForFrame("GOAL"));
        assertEquals(10, CourseFlow.scoreForFrame("challenge"));
        assertEquals(0, CourseFlow.scoreForFrame("unknown"));
        assertEquals(3, tree().scoreOf(THEME), "root scores by its own frame");
        assertEquals(0, tree().scoreOf("minecraft:story/invisible_mid"));
    }

    @Test
    void effectiveThresholdIsFrozenAtMinOfPresetAndRemainingScore() {
        CourseTree t = tree();
        // 剩余总分 3+3+10+1+1+3 = 21 -> 预设 15
        assertEquals(15, CourseFlow.effectiveThreshold(t, THEME, done(Set.of())));
        // 只完成 challenge_c 与根：剩余 3+1+1+3 = 8 -> 8
        assertEquals(8, CourseFlow.effectiveThreshold(t, THEME,
                done(ids(THEME, "minecraft:story/challenge_c"))));
        // 全部完成 -> 0（调用方跳过该主题）
        assertEquals(0, CourseFlow.effectiveThreshold(t, THEME,
                done(ids(THEME, "minecraft:story/goal_b", "minecraft:story/challenge_c",
                        "minecraft:story/task_a", "minecraft:story/task_d", "minecraft:story/goal_e"))));
        assertEquals(0, CourseFlow.effectiveThreshold(t, "missing:theme", done(Set.of())));
    }

    @Test
    void settleScoresOnlyNewlyDoneVisibleNodesOnceAndCountsRemaining() {
        CourseTree t = tree();
        Set<String> done = ids(THEME, "minecraft:story/task_a", "minecraft:story/invisible_mid",
                "minecraft:story/challenge_c");
        CourseFlow.Gain gain = CourseFlow.settle(t, THEME, done(done), ids(THEME));
        // invisible_mid 不是可见成就，不计分
        assertEquals(List.of("minecraft:story/challenge_c", "minecraft:story/task_a"), gain.newlyScored());
        assertEquals(11, gain.gained());
        assertEquals(21 - 3 - 1 - 10, gain.remainingScore());
        assertFalse(gain.allDone());

        // 已计入（基线或已计分）的节点不会再次计分
        CourseFlow.Gain again = CourseFlow.settle(t, THEME, done(done),
                ids(THEME, "minecraft:story/challenge_c", "minecraft:story/task_a"));
        assertTrue(again.newlyScored().isEmpty());
        assertEquals(0, again.gained());

        Set<String> all = ids(THEME, "minecraft:story/goal_b", "minecraft:story/challenge_c",
                "minecraft:story/task_a", "minecraft:story/task_d", "minecraft:story/goal_e");
        CourseFlow.Gain complete = CourseFlow.settle(t, THEME, done(all), Set.of());
        assertTrue(complete.allDone());
        assertEquals(0, complete.remainingScore());
    }

    @Test
    void visibleOrderIsPreorderWithSortedChildrenAndAncestorsFollowTheParentChain() {
        CourseTree t = tree();
        assertEquals(List.of(THEME, "minecraft:story/goal_b", "minecraft:story/challenge_c",
                "minecraft:story/task_a", "minecraft:story/goal_e", "minecraft:story/task_d"),
                t.visibleInTheme(THEME));
        assertEquals(List.of("minecraft:story/task_a", THEME),
                t.ancestors("minecraft:story/task_d"));
        assertEquals(List.of("minecraft:story/invisible_mid", THEME),
                t.ancestors("minecraft:story/challenge_c"));
        assertTrue(t.isAchievementRoot(THEME));
        assertFalse(t.isAchievementRoot("minecraft:story/task_a"));
        assertEquals(2, t.depthInTheme(THEME, "minecraft:story/challenge_c"));
        assertEquals(-1, t.depthInTheme(THEME, "other:child"));
    }

    @Test
    void initialCandidatesRequireAllAncestorsDoneIncludingInvisibleOnes() {
        CourseTree t = tree();
        // 初始：只有根没有祖先要求
        assertEquals(List.of(THEME), CourseFlow.candidates(t, THEME, "", CourseFlow.Reason.INITIAL,
                Set.of(), done(Set.of()), 0, 15).stream().map(CourseFlow.Candidate::id).toList());
        // 根完成后：goal_b 与 task_a 合格；challenge_c 的父节点 invisible_mid 未完成 -> 不合格
        List<CourseFlow.Candidate> afterRoot = CourseFlow.candidates(t, THEME, "", CourseFlow.Reason.INITIAL,
                Set.of(), done(ids(THEME)), 3, 15);
        assertEquals(List.of("minecraft:story/goal_b", "minecraft:story/task_a"),
                afterRoot.stream().map(CourseFlow.Candidate::id).toList());
        assertEquals("theme", afterRoot.get(0).relation());
        // 技术型中间节点也算祖先：完成后 challenge_c 才能进入候选
        List<CourseFlow.Candidate> withMid = CourseFlow.candidates(t, THEME, "", CourseFlow.Reason.INITIAL,
                Set.of(), done(ids(THEME, "minecraft:story/invisible_mid")), 3, 15);
        assertEquals(List.of("minecraft:story/goal_b", "minecraft:story/challenge_c", "minecraft:story/task_a"),
                withMid.stream().map(CourseFlow.Candidate::id).toList());
    }

    @Test
    void candidateScoreCapUsesCurrentScorePlusOwnScoreAgainstTheFrozenThreshold() {
        CourseTree t = tree();
        Set<String> done = ids(THEME, "minecraft:story/invisible_mid");
        // 当前 5，阈值 15：goal_b(3)+5=8 合格、task_a(1) 合格、challenge_c(10)+5=15 合格
        assertEquals(List.of("minecraft:story/goal_b", "minecraft:story/challenge_c", "minecraft:story/task_a"),
                CourseFlow.candidates(t, THEME, "", CourseFlow.Reason.INITIAL, Set.of(), done(done), 5, 15)
                        .stream().map(CourseFlow.Candidate::id).toList());
        // 当前 6：challenge_c 6+10=16>15 被积分上限剔除
        assertEquals(List.of("minecraft:story/goal_b", "minecraft:story/task_a"),
                CourseFlow.candidates(t, THEME, "", CourseFlow.Reason.INITIAL, Set.of(), done(done), 6, 15)
                        .stream().map(CourseFlow.Candidate::id).toList());
        // 上限过滤后为空由调用方直接换题
        assertTrue(CourseFlow.candidates(t, THEME, "", CourseFlow.Reason.INITIAL, Set.of(), done(done), 15, 15)
                .isEmpty());
    }

    @Test
    void afterTargetPrefersQualifiedDescendantsAtTheNearestLevel() {
        CourseTree t = tree();
        // 根完成、技术节点未完成：派生节点里 level 1 的 goal_b/task_a 合格（challenge_c 不合格）
        List<CourseFlow.Candidate> nearest = CourseFlow.candidates(t, THEME, THEME, CourseFlow.Reason.TARGET_DONE,
                Set.of(), done(ids(THEME)), 3, 15);
        assertEquals(List.of("minecraft:story/goal_b", "minecraft:story/task_a"),
                nearest.stream().map(CourseFlow.Candidate::id).toList());
        assertTrue(nearest.stream().allMatch(c -> c.relation().equals("descendant") && c.level() == 1));

        // level 1 全部完成：下一层里 task_d/goal_e 合格，challenge_c(s10) 因上限被剔除；
        // 即使 challenge_c 合格也会因为距离 2 大于 task_d/goal_e 的 2？两者同级 2，因此一起按前序排列。
        List<CourseFlow.Candidate> level2 = CourseFlow.candidates(t, THEME, THEME, CourseFlow.Reason.TARGET_DONE,
                Set.of(), done(ids(THEME, "minecraft:story/goal_b", "minecraft:story/task_a",
                        "minecraft:story/invisible_mid")), 7, 15);
        assertEquals(List.of("minecraft:story/goal_e", "minecraft:story/task_d"),
                level2.stream().map(CourseFlow.Candidate::id).toList());
        assertTrue(level2.stream().allMatch(c -> c.relation().equals("descendant") && c.level() == 2));
        // 同一层里多候选保持主题前序（challenge_c 合格时按前序排在 task_d 之前）
        List<CourseFlow.Candidate> level2All = CourseFlow.candidates(t, THEME, THEME, CourseFlow.Reason.TARGET_DONE,
                Set.of(), done(ids(THEME, "minecraft:story/goal_b", "minecraft:story/task_a",
                        "minecraft:story/invisible_mid")), 3, 15);
        assertEquals(List.of("minecraft:story/challenge_c", "minecraft:story/goal_e", "minecraft:story/task_d"),
                level2All.stream().map(CourseFlow.Candidate::id).toList());
    }

    @Test
    void afterTargetFallsBackToAllQualifiedNodesWhenNoDescendantQualifies() {
        CourseTree t = tree();
        // task_a 完成、task_d/goal_e 也完成了：task_a 没有合格派生节点；全局候选有 level1 的 goal_b 与 level2 的
        // challenge_c（invisible_mid 完成）
        Set<String> done = ids(THEME, "minecraft:story/task_a", "minecraft:story/task_d",
                "minecraft:story/goal_e", "minecraft:story/invisible_mid");
        List<CourseFlow.Candidate> fallback = CourseFlow.candidates(t, THEME, "minecraft:story/task_a",
                CourseFlow.Reason.TARGET_DONE, Set.of(), done(done), 5, 15);
        assertEquals(List.of("minecraft:story/goal_b", "minecraft:story/challenge_c"),
                fallback.stream().map(CourseFlow.Candidate::id).toList());
        assertTrue(fallback.stream().allMatch(c -> c.relation().equals("fallback")));
        // 全局候选也不看层级（否则 challenge_c 会被 goal_b 压掉）；这里按主题前序包含两层。
        assertEquals(List.of(1, 2), fallback.stream().map(CourseFlow.Candidate::level).toList());
    }

    @Test
    void stagnationCandidatesExcludeFailedMarksAndIgnoreHierarchy() {
        CourseTree t = tree();
        Set<String> done = ids(THEME, "minecraft:story/invisible_mid");
        List<CourseFlow.Candidate> out = CourseFlow.candidates(t, THEME, THEME, CourseFlow.Reason.STAGNATION,
                ids("minecraft:story/goal_b"), done(done), 3, 15);
        assertEquals(List.of("minecraft:story/challenge_c", "minecraft:story/task_a"),
                out.stream().map(CourseFlow.Candidate::id).toList());
        assertTrue(out.stream().allMatch(c -> c.relation().equals("other")));
        assertEquals(2, CourseFlow.failedCount(List.of("a", "b", "a")));
        assertEquals(3, CourseFlow.MAX_FAILED_MILESTONES);
        assertEquals(15, CourseFlow.STAGNANT_RUNS_TO_FAIL);
    }

    @Test
    void defaultRotationStartsAfterCurrentWrapsAndSkipsCurrentAndUnqualifiedThemes() {
        CourseTheme a = CourseTheme.of("a:root", "A", "", "a", Set.of(Checker.ADVANCEMENT), true);
        CourseTheme b = CourseTheme.of("b:root", "B", "", "b", Set.of(Checker.ADVANCEMENT), true);
        CourseTheme building = CourseTheme.of("builtin:building", "Building", "", "builtin",
                Set.of(Checker.GOAL_STEWARD), true);
        CourseTheme custom = CourseTheme.of("custom:1", "Custom", "", "custom", Set.of(Checker.GOAL_STEWARD), false);
        List<CourseTheme> catalog = List.of(a, b, building, custom);
        assertEquals("b:root", CourseFlow.pickNextTheme(catalog, "a:root", t -> true));
        assertEquals("a:root", CourseFlow.pickNextTheme(catalog, "custom:1", t -> true));
        assertEquals("builtin:building", CourseFlow.pickNextTheme(catalog, "a:root", t -> !t.id.equals("b:root")));
        assertEquals("builtin:building", CourseFlow.pickNextTheme(catalog, "b:root",
                t -> !t.id.equals("a:root")));
        assertEquals("a:root", CourseFlow.pickNextTheme(catalog, "missing:root", t -> true),
                "an unknown current theme starts at the catalog head");
        assertEquals("", CourseFlow.pickNextTheme(catalog, "a:root", t -> false));
        assertEquals("", CourseFlow.pickNextTheme(List.of(), "a:root", t -> true));
        assertEquals("", CourseFlow.pickNextTheme(List.of(a), "a:root", t -> true),
                "the only theme is the current theme and is never returned");
    }

    @Test
    void cycleStateSurvivesTheVersionTwoRoundTripAndRejectsOtherVersions() {
        CourseState s = CourseState.fresh("w", UUID.randomUUID());
        s.themeId = THEME;
        s.mode = CourseMode.ACTIVE;
        s.autonomySession = "session-7";
        s.themeVisitId = 4;
        s.themeScore = 7;
        s.effectiveThreshold = 15;
        s.stagnantRuns = 12;
        s.failedMilestones.add("minecraft:story/task_a");
        s.failedMilestones.add("minecraft:story/goal_b");
        s.scoredMilestones.add("minecraft:story/goal_b");
        s.baselineMilestones.add(THEME);
        s.curriculumRevision = 3_000_000_000L;
        s.lastAppliedVerdictRevision = 1_797_738_736_525_002L;
        s.lastConfirmedReview = new CourseState.LastConfirmedReview();
        s.lastConfirmedReview.advancementId = "minecraft:story/task_a";
        s.lastConfirmedReview.revision = 3_000_000_000L;

        CourseState back = CourseState.fromJson(s.toJson(), "w", s.companion());
        assertNotNull(back);
        assertEquals(CourseState.SCHEMA_VERSION, back.schemaVersion);
        assertEquals(4, back.themeVisitId);
        assertEquals(7, back.themeScore);
        assertEquals(15, back.effectiveThreshold);
        assertEquals(12, back.stagnantRuns);
        assertEquals(List.of("minecraft:story/task_a", "minecraft:story/goal_b"), back.failedMilestones);
        assertEquals(List.of("minecraft:story/goal_b"), back.scoredMilestones);
        assertEquals(List.of(THEME), back.baselineMilestones);
        assertEquals("session-7", back.autonomySession);
        assertEquals(3_000_000_000L, back.curriculumRevision);
        assertEquals(1_797_738_736_525_002L, back.lastAppliedVerdictRevision);
        assertEquals(3_000_000_000L, back.lastConfirmedReview.revision);

        com.google.gson.JsonObject v1 = s.toJson();
        v1.addProperty("schemaVersion", 1);
        assertNull(CourseState.fromJson(v1, "w", s.companion()));
        com.google.gson.JsonObject future = s.toJson();
        future.addProperty("schemaVersion", CourseState.SCHEMA_VERSION + 1);
        assertNull(CourseState.fromJson(future, "w", s.companion()));
        com.google.gson.JsonObject missing = s.toJson();
        missing.remove("schemaVersion");
        assertNull(CourseState.fromJson(missing, "w", s.companion()));
    }
}
