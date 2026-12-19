package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.autonomy.AutonomousService;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Client → Server: 主人客户端对 /numen autonomous 的校验结果。只有 ok 的 on/resume 才能把服务端状态推进到 ACTIVE。 */
public record AutonomousAckPayload(UUID companion, long requestId, String action, boolean ok, String reason)
        implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "autonomous_ack");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeVarLong(requestId);
        buf.writeUtf(action == null ? "status" : action, 32);
        buf.writeBoolean(ok);
        buf.writeUtf(reason == null ? "" : reason, 1024);
    }

    public static AutonomousAckPayload read(FriendlyByteBuf buf) {
        return new AutonomousAckPayload(buf.readUUID(), buf.readVarLong(), buf.readUtf(32), buf.readBoolean(),
                buf.readUtf(1024));
    }

    public static void handle(AutonomousAckPayload p, ServerPlayer player) {
        AutonomousService.ackFromClient(p, player);
    }
}
