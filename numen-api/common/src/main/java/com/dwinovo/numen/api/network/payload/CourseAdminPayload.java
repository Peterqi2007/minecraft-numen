package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.course.CourseServer;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Client → Server: 主题管理/课程状态 UI 的请求。服务端负责权限、自主模式编辑锁与课程版本校验。 */
public record CourseAdminPayload(UUID companion, String op, String json, long requestId) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "course_admin");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(op == null ? "" : op, 64);
        buf.writeUtf(json == null ? "" : json, 8192);
        buf.writeVarLong(requestId);
    }

    public static CourseAdminPayload read(FriendlyByteBuf buf) {
        return new CourseAdminPayload(buf.readUUID(), buf.readUtf(64), buf.readUtf(8192), buf.readVarLong());
    }

    public static void handle(CourseAdminPayload p, ServerPlayer player) {
        CourseServer.adminFromClient(p, player);
    }
}
