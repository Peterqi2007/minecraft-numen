package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.course.CourseServer;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Client → Server: 独立选题调用的模型选择结果。服务端校验 selectionId / revision / 周期 / 候选资格后提交目标。 */
public record CourseSelectMilestonePayload(UUID companion, long requestId, String selectionId, String advancementId,
                                           long curriculumRevision) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_select_milestone");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeVarLong(requestId);
        buf.writeUtf(selectionId == null ? "" : selectionId, 128);
        buf.writeUtf(advancementId == null ? "" : advancementId, 256);
        buf.writeVarLong(curriculumRevision);
    }

    public static CourseSelectMilestonePayload read(FriendlyByteBuf buf) {
        return new CourseSelectMilestonePayload(buf.readUUID(), buf.readVarLong(), buf.readUtf(128),
                buf.readUtf(256), buf.readVarLong());
    }

    public static void handle(CourseSelectMilestonePayload p, ServerPlayer player) {
        CourseServer.selectMilestoneFromClient(p, player);
    }
}
