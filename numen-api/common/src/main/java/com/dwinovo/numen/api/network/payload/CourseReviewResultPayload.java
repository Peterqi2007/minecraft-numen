package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.network.ClientPayloadSink;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Server → Client: CourseReview 的五类权威结果与最新课程状态。 */
public record CourseReviewResultPayload(UUID companion, long requestId, String result, String message,
                                        String advancementId, long curriculumRevision, boolean completed,
                                        String courseXml) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_review_result");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeVarLong(requestId);
        buf.writeUtf(result == null ? "" : result, 64);
        buf.writeUtf(message == null ? "" : message, 1024);
        buf.writeUtf(advancementId == null ? "" : advancementId, 256);
        buf.writeVarLong(curriculumRevision);
        buf.writeBoolean(completed);
        buf.writeUtf(courseXml == null ? "" : courseXml, 4096);
    }

    public static CourseReviewResultPayload read(FriendlyByteBuf buf) {
        return new CourseReviewResultPayload(buf.readUUID(), buf.readVarLong(), buf.readUtf(64), buf.readUtf(1024),
                buf.readUtf(256), buf.readVarLong(), buf.readBoolean(), buf.readUtf(4096));
    }

    public static void handle(CourseReviewResultPayload p) {
        ClientPayloadSink.courseReviewResult.accept(p);
    }
}
