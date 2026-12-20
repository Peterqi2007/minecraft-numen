package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.network.ClientPayloadSink;
import com.dwinovo.numen.api.network.NumenPayload;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Server → Client: 课程与自主模式的只读镜像（{@code <course>}、修订号、模式、本轮积分/阈值/失败标记/停滞数、
 * 以及等待独立选题时的候选请求）。
 *
 * <p>selectionJson 是 {@code CourseMilestoneSelection.Request} 的 JSON；没有待选题时为空串。
 */
public record CourseStatePayload(UUID companion, String worldKey, String mode, String themeId, String checker,
                                 String currentMilestoneId, long curriculumRevision, boolean completed,
                                 String courseXml, int completedGoalCount, int notMetCheckCount,
                                 String autonomySession, long themeVisitId, int themeScore,
                                 int effectiveThreshold, int remainingScore, List<String> failedMilestones,
                                 int stagnantRuns, String selectionJson)
        implements NumenPayload {

    public CourseStatePayload {
        failedMilestones = failedMilestones == null ? List.of() : List.copyOf(failedMilestones);
        selectionJson = selectionJson == null ? "" : selectionJson;
    }

    /** 兼容旧调用点（无周期状态、无待选题）。 */
    public CourseStatePayload(UUID companion, String worldKey, String mode, String themeId, String checker,
                              String currentMilestoneId, long curriculumRevision, boolean completed,
                              String courseXml, int completedGoalCount, int notMetCheckCount) {
        this(companion, worldKey, mode, themeId, checker, currentMilestoneId, curriculumRevision, completed,
                courseXml, completedGoalCount, notMetCheckCount, "", 0L, 0, 0, 0, List.of(), 0, "");
    }

    /** 兼容旧调用点（有自治会话 token，但无周期状态、无待选题）。 */
    public CourseStatePayload(UUID companion, String worldKey, String mode, String themeId, String checker,
                              String currentMilestoneId, long curriculumRevision, boolean completed,
                              String courseXml, int completedGoalCount, int notMetCheckCount,
                              String autonomySession) {
        this(companion, worldKey, mode, themeId, checker, currentMilestoneId, curriculumRevision, completed,
                courseXml, completedGoalCount, notMetCheckCount, autonomySession, 0L, 0, 0, 0, List.of(), 0, "");
    }

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_state");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(worldKey == null ? "" : worldKey, 256);
        buf.writeUtf(mode == null ? "" : mode, 64);
        buf.writeUtf(themeId == null ? "" : themeId, 128);
        buf.writeUtf(checker == null ? "" : checker, 64);
        buf.writeUtf(currentMilestoneId == null ? "" : currentMilestoneId, 256);
        buf.writeVarLong(curriculumRevision);
        buf.writeBoolean(completed);
        buf.writeUtf(courseXml == null ? "" : courseXml, 8192);
        buf.writeVarInt(completedGoalCount);
        buf.writeVarInt(notMetCheckCount);
        buf.writeUtf(autonomySession == null ? "" : autonomySession, 64);
        buf.writeVarLong(themeVisitId);
        buf.writeVarInt(themeScore);
        buf.writeVarInt(effectiveThreshold);
        buf.writeVarInt(remainingScore);
        buf.writeVarInt(failedMilestones.size());
        for (String id : failedMilestones) {
            buf.writeUtf(id == null ? "" : id, 256);
        }
        buf.writeVarInt(stagnantRuns);
        buf.writeUtf(selectionJson, 30000);
    }

    public static CourseStatePayload read(FriendlyByteBuf buf) {
        UUID companion = buf.readUUID();
        String worldKey = buf.readUtf(256);
        String mode = buf.readUtf(64);
        String themeId = buf.readUtf(128);
        String checker = buf.readUtf(64);
        String milestone = buf.readUtf(256);
        long revision = buf.readVarLong();
        boolean completed = buf.readBoolean();
        String xml = buf.readUtf(8192);
        int completedGoals = buf.readVarInt();
        int notMet = buf.readVarInt();
        String session = buf.readUtf(64);
        long visit = buf.readVarLong();
        int score = buf.readVarInt();
        int threshold = buf.readVarInt();
        int remaining = buf.readVarInt();
        int failedCount = Math.max(0, Math.min(buf.readVarInt(), 4096));
        List<String> failed = new ArrayList<>(failedCount);
        for (int i = 0; i < failedCount; i++) {
            failed.add(buf.readUtf(256));
        }
        int stagnant = buf.readVarInt();
        String selection = buf.readUtf(30000);
        return new CourseStatePayload(companion, worldKey, mode, themeId, checker, milestone, revision, completed,
                xml, completedGoals, notMet, session, visit, score, threshold, remaining, failed, stagnant, selection);
    }

    public static void handle(CourseStatePayload p) {
        ClientPayloadSink.courseState.accept(p);
    }
}
