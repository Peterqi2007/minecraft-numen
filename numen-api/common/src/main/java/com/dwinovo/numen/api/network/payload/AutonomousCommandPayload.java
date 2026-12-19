package com.dwinovo.numen.api.network.payload;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.network.ClientPayloadSink;
import com.dwinovo.numen.api.network.NumenPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Server → Client: /numen autonomous 发给主人客户端的大脑，由它校验 provider/Goal 并执行或拒绝。 */
public record AutonomousCommandPayload(UUID companion, String action, long requestId) implements NumenPayload {

    public static final ResourceLocation ID = new ResourceLocation(Constants.MOD_ID, "autonomous_command");

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUUID(companion);
        buf.writeUtf(action == null ? "status" : action, 32);
        buf.writeVarLong(requestId);
    }

    public static AutonomousCommandPayload read(FriendlyByteBuf buf) {
        return new AutonomousCommandPayload(buf.readUUID(), buf.readUtf(32), buf.readVarLong());
    }

    public static void handle(AutonomousCommandPayload p) {
        ClientPayloadSink.autonomousCommand.accept(p);
    }
}
