package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.autonomy.AutonomousService;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Client → Server: 主人 UI 发起的自主模式启停/暂停/继续/退出请求（只认主人）。 */
public record AutonomousActionPayload(UUID companion, String action) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "autonomous_action");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(action == null ? "status" : action, 32);
    }

    public static AutonomousActionPayload read(FriendlyByteBuf buf) {
        return new AutonomousActionPayload(buf.readUUID(), buf.readUtf(32));
    }

    public static void handle(AutonomousActionPayload p, ServerPlayer player) {
        AutonomousService.actionFromClient(p, player);
    }
}
