package com.dwinovo.numen.api.course;

import com.google.gson.JsonObject;

import java.util.UUID;

/**
 * 固定/开放课程的持久状态。不是动作执行账本：只保存课程位置、计数、版本与最近一次确认，用于丢弃迟到请求与幂等处理。
 */
public final class CourseState {

    public static final int SCHEMA_VERSION = 1;

    /** 最近一次成功确认的 advancement 与当时的 revision。 */
    public static final class LastConfirmedReview {
        public String advancementId = "";
        public long revision;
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
                && revision == lastConfirmedReview.revision;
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
        if (lastConfirmedReview != null) {
            JsonObject r = new JsonObject();
            r.addProperty("advancementId", lastConfirmedReview.advancementId);
            r.addProperty("revision", lastConfirmedReview.revision);
            o.add("lastConfirmedReview", r);
        }
        return o;
    }

    public static CourseState fromJson(JsonObject o, String expectedWorld, UUID expectedCompanion) {
        if (o == null) {
            return null;
        }
        CourseState s = new CourseState();
        s.schemaVersion = num(o, "schemaVersion", SCHEMA_VERSION);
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
        if (o.has("lastConfirmedReview") && o.get("lastConfirmedReview").isJsonObject()) {
            JsonObject r = o.getAsJsonObject("lastConfirmedReview");
            LastConfirmedReview l = new LastConfirmedReview();
            l.advancementId = str(r, "advancementId");
            l.revision = num(r, "revision", 0L);
            s.lastConfirmedReview = l;
        }
        return s;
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
