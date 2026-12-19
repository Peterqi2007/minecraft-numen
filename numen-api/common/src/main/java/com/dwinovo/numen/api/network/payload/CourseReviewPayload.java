package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.course.CourseServer;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Client → Server: CourseReview 调用时绑定的快照 (companion, advancementId, curriculumRevision, requestId)。 */
public record CourseReviewPayload(UUID companion, String advancementId, long curriculumRevision, long requestId)
        implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_review");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(advancementId == null ? "" : advancementId, 256);
        buf.writeVarLong(curriculumRevision);
        buf.writeVarLong(requestId);
    }

    public static CourseReviewPayload read(FriendlyByteBuf buf) {
        return new CourseReviewPayload(buf.readUUID(), buf.readUtf(256), buf.readVarLong(), buf.readVarLong());
    }

    public static void handle(CourseReviewPayload p, ServerPlayer player) {
        CourseServer.reviewFromClient(p, player);
    }
}
