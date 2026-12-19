package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.autonomy.AutonomousService;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * Client → Server:主人客户端在自治会话里按了停止(OWNER_STOP)。
 * 服务端不改变课程模式或原生停牌,只把当前自治会话轮换成一个新 token;旧 token 的已收/迟到事件因此失效。
 */
public record AutonomyBoundaryPayload(UUID companion, String reason) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "autonomy_boundary");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(reason == null ? "" : reason, 256);
    }

    public static AutonomyBoundaryPayload read(FriendlyByteBuf buf) {
        return new AutonomyBoundaryPayload(buf.readUUID(), buf.readUtf(256));
    }

    public static void handle(AutonomyBoundaryPayload p, ServerPlayer player) {
        AutonomousService.boundaryFromClient(p, player);
    }
}
