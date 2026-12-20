package com.dwinovo.numen.api.autonomy;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.course.CourseMode;
import com.dwinovo.numen.api.course.CourseServer;
import com.dwinovo.numen.api.course.CourseState;
import com.dwinovo.numen.api.entity.CompanionRegistry;
import com.dwinovo.numen.api.network.NumenNetwork;
import com.dwinovo.numen.api.network.payload.AutonomousAckPayload;
import com.dwinovo.numen.api.network.payload.AutonomousCommandPayload;
import com.dwinovo.numen.api.network.payload.AutonomousActionPayload;
import com.dwinovo.numen.api.network.payload.AutonomyBoundaryPayload;
import com.dwinovo.numen.api.platform.Services;
import com.dwinovo.numen.api.program.ServerPrograms;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 服务端 {@code /numen autonomous} 命令与主人客户端之间的校验握手。
 *
 * <p>模型、语言脑、聊天都不经过这里：它只改自主/课程状态并驱动客户端 LoopHost 的启停。
 * {@code on}/{@code resume} 只有在主人客户端在线且客户端确认 provider 可用、没有手动 Goal、
 * 当前状态合法之后才进入 ACTIVE；{@code off}/{@code pause}/{@code stop} 在客户端离线时也能推进服务端状态。
 */
public final class AutonomousService {

    private AutonomousService() {}

    private record Pending(UUID companion, String action, UUID requester) {}

    private static final AtomicLong IDS = new AtomicLong();
    private static final Map<Long, Pending> PENDING = new ConcurrentHashMap<>();

    public static final String ACTION_STATUS = "status";
    public static final String ACTION_ON = "on";
    public static final String ACTION_OFF = "off";
    public static final String ACTION_PAUSE = "pause";
    public static final String ACTION_RESUME = "resume";
    public static final String ACTION_STOP = "stop";

    private static final java.util.Set<String> SAFE_ADMIN_ACTIONS =
            java.util.Set.of(ACTION_STATUS, ACTION_PAUSE, ACTION_STOP, ACTION_OFF);
    private static final java.util.Set<String> ALL_ACTIONS =
            java.util.Set.of(ACTION_STATUS, ACTION_ON, ACTION_OFF, ACTION_PAUSE, ACTION_RESUME, ACTION_STOP);

    /** {@code /numen autonomous} 的无目标 status：列出调用者名下的同伴（管理员列出全部）。 */
    public static int status(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        UUID caller = source.getPlayer() == null ? null : source.getPlayer().getUUID();
        boolean admin = Services.permissions().isAdmin(source);
        var registry = CompanionRegistry.get(server);
        List<Map.Entry<UUID, CompanionRegistry.Entry>> list = admin || caller == null
                ? registry.all().stream().filter(id -> registry.find(id) != null)
                    .map(id -> Map.entry(id, registry.find(id))).toList()
                : registry.ownedBy(caller);
        if (list.isEmpty()) {
            source.sendFailure(Component.literal("No companion is available to you."));
            return 0;
        }
        for (Map.Entry<UUID, CompanionRegistry.Entry> e : list) {
            source.sendSuccess(() -> Component.literal(statusLine(server, e.getKey(), e.getValue().name())), false);
        }
        return 1;
    }

    private static String statusLine(MinecraftServer server, UUID companion, String name) {
        CourseServer cs = CourseServer.find(server);
        if (cs == null) {
            return name + ": course service is not loaded";
        }
        CourseState state = cs.state(companion);
        return name + ": mode=" + state.mode + " theme=" + (state.themeId.isBlank() ? "(none)" : state.themeId)
                + " milestone=" + (state.currentMilestoneId.isBlank() ? "(none)" : state.currentMilestoneId)
                + " checker=" + state.checker + " revision=" + state.curriculumRevision;
    }

    /** 一条带目标的命令。 */
    public static int command(CommandSourceStack source, String companionName, String action) {
        action = action == null ? ACTION_STATUS : action.toLowerCase(java.util.Locale.ROOT);
        if (!ALL_ACTIONS.contains(action)) {
            source.sendFailure(Component.literal("Unknown autonomous action: " + action));
            return 0;
        }
        MinecraftServer server = source.getServer();
        var registry = CompanionRegistry.get(server);
        List<Map.Entry<UUID, CompanionRegistry.Entry>> named = registry.all().stream()
                .filter(id -> registry.find(id) != null)
                .filter(id -> registry.find(id).name().equals(companionName))
                .map(id -> Map.entry(id, registry.find(id))).toList();
        if (named.isEmpty()) {
            source.sendFailure(Component.literal("No companion named " + companionName + " exists."));
            return 0;
        }
        if (named.size() > 1) {
            source.sendFailure(Component.literal("More than one companion is named " + companionName + "."));
            return 0;
        }
        UUID companion = named.get(0).getKey();
        CompanionRegistry.Entry entry = named.get(0).getValue();
        ServerPlayer player = source.getPlayer();
        UUID caller = player == null ? null : player.getUUID();
        boolean owner = caller != null && caller.equals(entry.owner());
        boolean admin = Services.permissions().isAdmin(source);
        if (!owner) {
            if (!admin) {
                source.sendFailure(Component.literal("You may not control another player's companion."));
                return 0;
            }
            if (!SAFE_ADMIN_ACTIONS.contains(action)) {
                source.sendFailure(Component.literal("Administrators may only use status, pause, stop or off."));
                return 0;
            }
        }
        CourseServer cs = CourseServer.find(server);
        if (cs == null) {
            source.sendFailure(Component.literal("The course service is not loaded."));
            return 0;
        }
        CourseState state = cs.state(companion);
        CourseMode mode = state.mode;
        switch (action) {
            case ACTION_STATUS -> {
                source.sendSuccess(() -> Component.literal(statusLine(server, companion, entry.name())), false);
                return 1;
            }
            case ACTION_OFF -> {
                dropPending(companion);
                cs.setModeAndCommit(companion, CourseMode.DISABLED);
                ServerPrograms.ownerGone(companion);
                sendToOwner(server, entry.owner(), companion, ACTION_OFF);
                reply(source, entry.name(), "autonomous mode is now off");
                return 1;
            }
            case ACTION_PAUSE -> {
                if (mode == CourseMode.DISABLED) {
                    source.sendFailure(Component.literal(entry.name() + " is not in autonomous mode."));
                    return 0;
                }
                dropPending(companion);
                cs.setModeAndCommit(companion, CourseMode.PAUSED);
                ServerPrograms.ownerGone(companion);
                sendToOwner(server, entry.owner(), companion, ACTION_PAUSE);
                reply(source, entry.name(), "autonomous mode is paused");
                return 1;
            }
            case ACTION_STOP -> {
                if (mode == CourseMode.DISABLED) {
                    source.sendFailure(Component.literal(entry.name() + " is not in autonomous mode."));
                    return 0;
                }
                dropPending(companion);
                cs.setModeAndCommit(companion, CourseMode.STOPPED);
                ServerPrograms.ownerGone(companion);
                sendToOwner(server, entry.owner(), companion, ACTION_STOP);
                reply(source, entry.name(), "autonomous mode stopped");
                return 1;
            }
            case ACTION_ON -> {
                if (mode != CourseMode.DISABLED) {
                    source.sendFailure(Component.literal(entry.name() + " is already in autonomous mode; use resume or off."));
                    return 0;
                }
                if (missingTheme(cs, state)) {
                    source.sendFailure(Component.literal(entry.name() + " has no available course theme ("
                            + state.themeId + "); select a theme before autonomous mode."));
                    return 0;
                }
                return askClientToEnable(source, cs, companion, entry, ACTION_ON);
            }
            case ACTION_RESUME -> {
                if (mode != CourseMode.PAUSED && mode != CourseMode.STOPPED && mode != CourseMode.PAUSED_RECOVERY) {
                    source.sendFailure(Component.literal(entry.name() + " has no paused or stopped autonomous course to resume."));
                    return 0;
                }
                if (missingTheme(cs, state)) {
                    source.sendFailure(Component.literal(entry.name() + " has no available course theme ("
                            + state.themeId + "); select a theme before autonomous mode."));
                    return 0;
                }
                return askClientToEnable(source, cs, companion, entry, ACTION_RESUME);
            }
            default -> {
                source.sendFailure(Component.literal("Unknown autonomous action."));
                return 0;
            }
        }
    }

    /** 课程还指着一个已不存在的主题:不能带着它进入/恢复自主。空主题交给后续原有校验。 */
    private static boolean missingTheme(CourseServer cs, CourseState state) {
        return state.themeId != null && !state.themeId.isBlank() && cs.themes().find(state.themeId).isEmpty();
    }

    private static int askClientToEnable(CommandSourceStack source, CourseServer cs, UUID companion,
                                         CompanionRegistry.Entry entry, String action) {
        MinecraftServer server = source.getServer();
        ServerPlayer owner = server.getPlayerList().getPlayer(entry.owner());
        if (owner == null) {
            source.sendFailure(Component.literal(entry.name() + "'s owner is not online; the client must validate the provider first."));
            return 0;
        }
        long id = IDS.incrementAndGet();
        PENDING.put(id, new Pending(companion, action, entry.owner()));
        NumenNetwork.sendToPlayer(owner, new AutonomousCommandPayload(companion, action, id));
        reply(source, entry.name(), "waiting for the owner's client to validate the provider and goal state");
        return 1;
    }

    private static void sendToOwner(MinecraftServer server, UUID ownerId, UUID companion, String action) {
        ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
        if (owner != null) {
            NumenNetwork.sendToPlayer(owner, new AutonomousCommandPayload(companion, action, IDS.incrementAndGet()));
        }
    }

    /** 主人 UI 发起的动作；只认主人，其余一律忽略。与命令共用同一套模式与握手。 */
    public static void actionFromClient(AutonomousActionPayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        if (entry == null || !entry.owner().equals(player.getUUID())) {
            return;
        }
        CourseServer cs = CourseServer.find(server);
        if (cs == null) {
            return;
        }
        String action = p.action() == null ? ACTION_STATUS : p.action().toLowerCase(java.util.Locale.ROOT);
        CourseState state = cs.state(p.companion());
        switch (action) {
            case ACTION_STATUS -> cs.pushState(p.companion());
            case ACTION_OFF -> {
                dropPending(p.companion());
                cs.setModeAndCommit(p.companion(), CourseMode.DISABLED);
                ServerPrograms.ownerGone(p.companion());
                sendToOwner(server, entry.owner(), p.companion(), ACTION_OFF);
            }
            case ACTION_PAUSE -> {
                if (state.mode != CourseMode.DISABLED) {
                    dropPending(p.companion());
                    cs.setModeAndCommit(p.companion(), CourseMode.PAUSED);
                    ServerPrograms.ownerGone(p.companion());
                    sendToOwner(server, entry.owner(), p.companion(), ACTION_PAUSE);
                }
            }
            case ACTION_STOP -> {
                if (state.mode != CourseMode.DISABLED) {
                    dropPending(p.companion());
                    cs.setModeAndCommit(p.companion(), CourseMode.STOPPED);
                    ServerPrograms.ownerGone(p.companion());
                    sendToOwner(server, entry.owner(), p.companion(), ACTION_STOP);
                }
            }
            case ACTION_ON -> {
                if (state.mode == CourseMode.DISABLED) {
                    long id = IDS.incrementAndGet();
                    PENDING.put(id, new Pending(p.companion(), ACTION_ON, entry.owner()));
                    NumenNetwork.sendToPlayer(player, new AutonomousCommandPayload(p.companion(), ACTION_ON, id));
                }
            }
            case ACTION_RESUME -> {
                if (state.mode == CourseMode.PAUSED || state.mode == CourseMode.STOPPED
                        || state.mode == CourseMode.PAUSED_RECOVERY) {
                    long id = IDS.incrementAndGet();
                    PENDING.put(id, new Pending(p.companion(), ACTION_RESUME, entry.owner()));
                    NumenNetwork.sendToPlayer(player, new AutonomousCommandPayload(p.companion(), ACTION_RESUME, id));
                }
            }
            default -> { }
        }
    }

    private static void reply(CommandSourceStack source, String companion, String text) {
        source.sendSuccess(() -> Component.literal(companion + ": " + text), false);
    }

    /** 主人客户端对 on/resume 的校验结果。 */
    public static void ackFromClient(AutonomousAckPayload ack, ServerPlayer player) {
        Pending pending = PENDING.remove(ack.requestId());
        if (pending == null || !pending.companion().equals(ack.companion())
                || !pending.action().equals(ack.action())) {
            Constants.LOG.debug("[numen-autonomous] ignored stale ack {} from {}", ack.requestId(), player.getUUID());
            return;
        }
        MinecraftServer server = player.server;
        if (!pending.requester().equals(player.getUUID())) {
            Constants.LOG.warn("[numen-autonomous] ack {} from a non-owner {} ignored", ack.requestId(), player.getUUID());
            return;
        }
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(pending.companion());
        if (entry == null) {
            return;
        }
        CourseServer cs = CourseServer.find(server);
        if (cs == null) {
            return;
        }
        if (!ack.ok()) {
            Constants.LOG.info("[numen-autonomous] {} refused {} for {}: {}", player.getName().getString(),
                    pending.action(), entry.name(), ack.reason());
            player.sendSystemMessage(Component.literal(entry.name() + ": autonomous " + pending.action()
                    + " refused: " + ack.reason()));
            return;
        }
        CourseState state = cs.state(pending.companion());
        if (ACTION_ON.equals(pending.action()) && state.mode != CourseMode.DISABLED) {
            Constants.LOG.info("[numen-autonomous] ignored stale on ack for {} (mode={})", entry.name(), state.mode);
            return;
        }
        if (ACTION_RESUME.equals(pending.action()) && state.mode != CourseMode.PAUSED
                && state.mode != CourseMode.STOPPED && state.mode != CourseMode.PAUSED_RECOVERY) {
            Constants.LOG.info("[numen-autonomous] ignored stale resume ack for {} (mode={})", entry.name(), state.mode);
            return;
        }
        CourseMode target = switch (pending.action()) {
            case ACTION_ON -> CourseMode.ACTIVE;
            case ACTION_RESUME -> {
                if (state.mode == CourseMode.PAUSED || state.mode == CourseMode.STOPPED
                        || state.mode == CourseMode.PAUSED_RECOVERY) {
                    yield CourseMode.ACTIVE;
                }
                yield state.mode;
            }
            default -> state.mode;
        };
        if (target == CourseMode.ACTIVE) {
            cs.setModeAndCommit(pending.companion(), CourseMode.ACTIVE);
            cs.pushState(pending.companion());
            player.sendSystemMessage(Component.literal(entry.name() + ": autonomous mode is active"));
        } else {
            player.sendSystemMessage(Component.literal(entry.name() + ": autonomous mode is already " + state.mode));
        }
    }

    private static void dropPending(UUID companion) {
        PENDING.entrySet().removeIf(e -> e.getValue().companion().equals(companion));
    }

    /** 主人客户端按了停止:只轮换自治会话,不改模式、不加新的停牌。 */
    public static void boundaryFromClient(AutonomyBoundaryPayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        if (entry == null || !entry.owner().equals(player.getUUID())) {
            return;
        }
        CourseServer cs = CourseServer.find(server);
        if (cs == null) {
            return;
        }
        dropPending(p.companion());
        cs.rotateAutonomySession(p.companion(), p.reason() == null || p.reason().isBlank()
                ? "owner_stop" : p.reason());
        Constants.LOG.info("[numen-autonomous] {} handled autonomy boundary {} from {}", entry.name(),
                p.reason(), player.getName().getString());
    }
}
