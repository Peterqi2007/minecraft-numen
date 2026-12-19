package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.network.ClientPayloadSink;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Server → Client: 主题/课程 UI 请求的答复（主题表、课程状态或错误）。 */
public record CourseAdminResultPayload(UUID companion, long requestId, boolean ok, String error, String json)
        implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_admin_result");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeVarLong(requestId);
        buf.writeBoolean(ok);
        buf.writeUtf(error == null ? "" : error, 1024);
        buf.writeUtf(json == null ? "" : json, 16384);
    }

    public static CourseAdminResultPayload read(FriendlyByteBuf buf) {
        return new CourseAdminResultPayload(buf.readUUID(), buf.readVarLong(), buf.readBoolean(), buf.readUtf(1024),
                buf.readUtf(16384));
    }

    public static void handle(CourseAdminResultPayload p) {
        ClientPayloadSink.courseAdminResult.accept(p);
    }
}
