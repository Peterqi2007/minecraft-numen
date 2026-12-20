package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.network.ClientPayloadSink;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * Server → Client: 独立选题提交结果。result = OK / INVALID（参数不在冻结候选集里，可重发一次）/
 * STALE（selectionId、revision 或周期已变化，不再重试）/ ERROR（保存失败）。
 */
public record CourseSelectResultPayload(UUID companion, long requestId, String selectionId, String result,
                                        String message, String advancementId, long curriculumRevision,
                                        boolean completed, String courseXml) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_select_result");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeVarLong(requestId);
        buf.writeUtf(selectionId == null ? "" : selectionId, 128);
        buf.writeUtf(result == null ? "" : result, 32);
        buf.writeUtf(message == null ? "" : message, 1024);
        buf.writeUtf(advancementId == null ? "" : advancementId, 256);
        buf.writeVarLong(curriculumRevision);
        buf.writeBoolean(completed);
        buf.writeUtf(courseXml == null ? "" : courseXml, 4096);
    }

    public static CourseSelectResultPayload read(FriendlyByteBuf buf) {
        return new CourseSelectResultPayload(buf.readUUID(), buf.readVarLong(), buf.readUtf(128), buf.readUtf(32),
                buf.readUtf(1024), buf.readUtf(256), buf.readVarLong(), buf.readBoolean(), buf.readUtf(4096));
    }

    public static void handle(CourseSelectResultPayload p) {
        ClientPayloadSink.courseSelectResult.accept(p);
    }
}
