package com.dwinovo.numen.api.platform;

import com.dwinovo.numen.api.network.NumenPayload;
import com.dwinovo.numen.api.platform.services.INetworkChannel;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** 单测里的网络:不真正发包,只把客户端发往服务端的 payload 收集起来供用例断言。 */
public final class TestNetwork implements INetworkChannel {

    /** 客户端发往服务端的 payload(分片前会被 Fragments 包装;本项目测试只用小 payload)。 */
    public static final List<NumenPayload> SENT = new CopyOnWriteArrayList<>();

    public static void clear() {
        SENT.clear();
    }

    public static <T extends NumenPayload> List<T> sent(Class<T> type) {
        return SENT.stream().filter(type::isInstance).map(type::cast).toList();
    }

    @Override
    public <T extends NumenPayload> void registerClientToServer(ResourceLocation id,
                                                                Function<FriendlyByteBuf, T> decoder,
                                                                BiConsumer<T, ServerPlayer> handler,
                                                                Execution execution) {
    }

    @Override
    public void sendToServer(NumenPayload payload) {
        SENT.add(payload);
    }

    @Override
    public <T extends NumenPayload> void registerServerToClient(ResourceLocation id,
                                                                Function<FriendlyByteBuf, T> decoder,
                                                                Consumer<T> handler) {
    }

    @Override
    public void sendToPlayer(ServerPlayer player, NumenPayload payload) {
    }

    @Override
    public boolean canSend(ServerPlayer player, ResourceLocation id) {
        return true;
    }

    @Override
    public void requireOnClient(ResourceLocation proof, Supplier<Component> refusal) {
    }
}
