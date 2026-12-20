package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.network.ClientPayloadSink;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Server → Client: 对一个完整 run 结束的处理结果。action = CONTINUE / TRANSITIONED / SELECTING / PAUSED / IGNORED。 */
public record CourseRunResultPayload(UUID companion, long requestId, String action, String message) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_run_result");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeVarLong(requestId);
        buf.writeUtf(action == null ? "" : action, 32);
        buf.writeUtf(message == null ? "" : message, 1024);
    }

    public static CourseRunResultPayload read(FriendlyByteBuf buf) {
        return new CourseRunResultPayload(buf.readUUID(), buf.readVarLong(), buf.readUtf(32), buf.readUtf(1024));
    }

    public static void handle(CourseRunResultPayload p) {
        ClientPayloadSink.courseRunResult.accept(p);
    }
}
