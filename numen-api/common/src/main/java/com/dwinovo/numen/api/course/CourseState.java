package com.dwinovo.numen.api.course;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 固定/开放课程的持久状态。不是动作执行账本：只保存课程位置、计数、版本、主题访问周期状态与最近一次确认，
 * 用于丢弃迟到请求与幂等处理。运行态的 pendingTransition / 收尾 / 在飞选题不在这里（Q8）。
 *
 * <p>schemaVersion 2 起保存固定成就主题的单次访问周期状态；v1 与更早的文件不迁移，直接丢弃（Q10）。
 */
public final class CourseState {

    public static final int SCHEMA_VERSION = 2;

    /** 最近一次成功确认的 advancement 与当时的 revision。 */
    public static final class LastConfirmedReview {
        public String advancementId = "";
        public long revision;
        /** 确认所属的主题访问周期；换题后旧周期的重复确认不再算 ALREADY_CONFIRMED。 */
        public long themeVisitId;
    }

    public int schemaVersion = SCHEMA_VERSION;
    public String worldKey = "";
    public String companionUuid = "";
    public CourseMode mode = CourseMode.DISABLED;
    public String themeId = "";
    public Checker checker = Checker.ADVANCEMENT;
    public String currentMilestoneId = "";
    public int completedGoalCount;
    public int notMetCheckCount;
    public long curriculumRevision;
    public long lastAppliedVerdictRevision;
    public LastConfirmedReview lastConfirmedReview;
    /** 当前开放主题 Goal 的稳定身份（只用于事件幂等，不是任务账本）。 */
    public String currentGoalId = "";
    /**
     * 当前自治会话的作用域 token。服务端签发;不变量:只有 mode=ACTIVE 时允许非空。
     * 自治产生的队列事件和迟到结果都带它;旧 token 在关闭或轮换后永久失效。不是任务账本、不参与模型上下文。
     */
    public String autonomySession = "";

    // ---- 固定成就主题的单次访问周期（schema v2；每次主题切换整组清零） ----

    /** 主题访问周期标识：每进入一个主题（含切换、手动选择）递增；常与 revision 一起校验迟到结果。 */
    public long themeVisitId;
    /** 本轮（本次主题访问）累计积分。 */
    public int themeScore;
    /** 进入主题时冻结的有效阈值 min(15, 剩余未完成可见成就总分)；未初始化或主题全部完成时为 0。 */
    public int effectiveThreshold;
    /** 本轮累计失败标记（里程碑 id）。任何本轮积分都会清空；失败标记数达到 3 时换题。 */
    public List<String> failedMilestones = new ArrayList<>();
    /** 连续没有新增积分的完整 run 数。 */
    public int stagnantRuns;
    /** 本轮已计分的里程碑 id（去重）。 */
    public List<String> scoredMilestones = new ArrayList<>();
    /** 本轮计分基线：进入周期时已完成、以及非 ACTIVE 期间完成的里程碑 id（永不计分）。 */
    public List<String> baselineMilestones = new ArrayList<>();

    public static CourseState fresh(String worldKey, UUID companion) {
        CourseState s = new CourseState();
        s.worldKey = worldKey == null ? "" : worldKey;
        s.companionUuid = companion.toString();
        return s;
    }

    public UUID companion() {
        return UUID.fromString(companionUuid);
    }

    public boolean hasConfirmedReview(String advancementId, long revision) {
        return lastConfirmedReview != null && advancementId != null
                && advancementId.equals(lastConfirmedReview.advancementId)
                && revision == lastConfirmedReview.revision
                && lastConfirmedReview.themeVisitId == themeVisitId;
    }

    /** 文件里的 schemaVersion；缺失或不是数字时是 -1。 */
    public static int schemaVersionOf(JsonObject o) {
        if (o == null || !o.has("schemaVersion") || !o.get("schemaVersion").isJsonPrimitive()) {
            return -1;
        }
        try {
            return o.get("schemaVersion").getAsInt();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("schemaVersion", schemaVersion);
        o.addProperty("worldKey", worldKey);
        o.addProperty("companionUuid", companionUuid);
        o.addProperty("mode", mode.name());
        o.addProperty("themeId", themeId);
        o.addProperty("checker", checker.name());
        o.addProperty("currentMilestoneId", currentMilestoneId);
        o.addProperty("completedGoalCount", completedGoalCount);
        o.addProperty("notMetCheckCount", notMetCheckCount);
        o.addProperty("curriculumRevision", curriculumRevision);
        o.addProperty("lastAppliedVerdictRevision", lastAppliedVerdictRevision);
        o.addProperty("currentGoalId", currentGoalId);
        o.addProperty("autonomySession", autonomySession);
        o.addProperty("themeVisitId", themeVisitId);
        o.addProperty("themeScore", themeScore);
        o.addProperty("effectiveThreshold", effectiveThreshold);
        o.addProperty("stagnantRuns", stagnantRuns);
        o.add("failedMilestones", array(failedMilestones));
        o.add("scoredMilestones", array(scoredMilestones));
        o.add("baselineMilestones", array(baselineMilestones));
        if (lastConfirmedReview != null) {
            JsonObject r = new JsonObject();
            r.addProperty("advancementId", lastConfirmedReview.advancementId);
            r.addProperty("revision", lastConfirmedReview.revision);
            r.addProperty("themeVisitId", lastConfirmedReview.themeVisitId);
            o.add("lastConfirmedReview", r);
        }
        return o;
    }

    /** 只接受 schemaVersion=2；旧版本与未来版本都返回 null（由存储层决定丢弃或拒绝）。 */
    public static CourseState fromJson(JsonObject o, String expectedWorld, UUID expectedCompanion) {
        if (o == null || schemaVersionOf(o) != SCHEMA_VERSION) {
            return null;
        }
        CourseState s = new CourseState();
        s.schemaVersion = SCHEMA_VERSION;
        s.worldKey = str(o, "worldKey");
        s.companionUuid = str(o, "companionUuid");
        if (s.companionUuid.isBlank()) {
            s.companionUuid = expectedCompanion == null ? "" : expectedCompanion.toString();
        }
        if (expectedWorld != null && !expectedWorld.isBlank() && !s.worldKey.isBlank() && !expectedWorld.equals(s.worldKey)) {
            // 文件被复制到别的存档：不直接采信。
            return null;
        }
        if (s.worldKey.isBlank() && expectedWorld != null) {
            s.worldKey = expectedWorld;
        }
        s.mode = enumOf(CourseMode.class, str(o, "mode"), CourseMode.DISABLED);
        s.themeId = str(o, "themeId");
        s.checker = enumOf(Checker.class, str(o, "checker"), Checker.ADVANCEMENT);
        s.currentMilestoneId = str(o, "currentMilestoneId");
        s.completedGoalCount = num(o, "completedGoalCount", 0);
        s.notMetCheckCount = num(o, "notMetCheckCount", 0);
        s.curriculumRevision = num(o, "curriculumRevision", 0L);
        s.lastAppliedVerdictRevision = num(o, "lastAppliedVerdictRevision", 0L);
        s.currentGoalId = str(o, "currentGoalId");
        s.autonomySession = str(o, "autonomySession");
        s.themeVisitId = num(o, "themeVisitId", 0L);
        s.themeScore = num(o, "themeScore", 0);
        s.effectiveThreshold = num(o, "effectiveThreshold", 0);
        s.stagnantRuns = num(o, "stagnantRuns", 0);
        s.failedMilestones = strList(o, "failedMilestones");
        s.scoredMilestones = strList(o, "scoredMilestones");
        s.baselineMilestones = strList(o, "baselineMilestones");
        if (o.has("lastConfirmedReview") && o.get("lastConfirmedReview").isJsonObject()) {
            JsonObject r = o.getAsJsonObject("lastConfirmedReview");
            LastConfirmedReview l = new LastConfirmedReview();
            l.advancementId = str(r, "advancementId");
            l.revision = num(r, "revision", 0L);
            l.themeVisitId = num(r, "themeVisitId", 0L);
            s.lastConfirmedReview = l;
        }
        return s;
    }

    private static JsonArray array(List<String> values) {
        JsonArray arr = new JsonArray();
        if (values != null) {
            for (String v : values) {
                if (v != null && !v.isBlank()) {
                    arr.add(v);
                }
            }
        }
        return arr;
    }

    private static List<String> strList(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (o.has(key) && o.get(key).isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray(key)) {
                if (e.isJsonPrimitive()) {
                    String v = e.getAsString();
                    if (!v.isBlank() && !out.contains(v)) {
                        out.add(v);
                    }
                }
            }
        }
        return out;
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static long num(JsonObject o, String key, long fallback) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsLong() : fallback;
    }

    private static int num(JsonObject o, String key, int fallback) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : fallback;
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String name, E fallback) {
        try {
            return name == null || name.isBlank() ? fallback : Enum.valueOf(type, name);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
