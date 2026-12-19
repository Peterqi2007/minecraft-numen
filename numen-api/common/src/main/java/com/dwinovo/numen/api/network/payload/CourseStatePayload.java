package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.network.ClientPayloadSink;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Server → Client: 课程与自主模式的只读镜像（{@code <course>}、修订号、模式）。事件只是通知，收到后以服务端状态为准。 */
public record CourseStatePayload(UUID companion, String worldKey, String mode, String themeId, String checker,
                                 String currentMilestoneId, long curriculumRevision, boolean completed,
                                 String courseXml, int completedGoalCount, int notMetCheckCount,
                                 String autonomySession)
        implements NumenPayload {

    /** 兼容旧调用点:没有自治会话 token。生产路径应显式传入服务端的 token。 */
    public CourseStatePayload(UUID companion, String worldKey, String mode, String themeId, String checker,
                              String currentMilestoneId, long curriculumRevision, boolean completed,
                              String courseXml, int completedGoalCount, int notMetCheckCount) {
        this(companion, worldKey, mode, themeId, checker, currentMilestoneId, curriculumRevision, completed,
                courseXml, completedGoalCount, notMetCheckCount, "");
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
        buf.writeUtf(courseXml == null ? "" : courseXml, 4096);
        buf.writeVarInt(completedGoalCount);
        buf.writeVarInt(notMetCheckCount);
        buf.writeUtf(autonomySession == null ? "" : autonomySession, 64);
    }

    public static CourseStatePayload read(FriendlyByteBuf buf) {
        return new CourseStatePayload(buf.readUUID(), buf.readUtf(256), buf.readUtf(64), buf.readUtf(128),
                buf.readUtf(64), buf.readUtf(256), buf.readVarLong(), buf.readBoolean(), buf.readUtf(4096),
                buf.readVarInt(), buf.readVarInt(), buf.readUtf(64));
    }

    public static void handle(CourseStatePayload p) {
        ClientPayloadSink.courseState.accept(p);
    }
}
