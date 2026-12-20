package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.autonomy.Autonomy;
import com.dwinovo.numen.api.autonomy.AutonomyMode;
import com.dwinovo.numen.api.entity.CompanionRegistry;
import com.dwinovo.numen.api.entity.NumenPlayer;
import com.dwinovo.numen.api.home.Homes;
import com.dwinovo.numen.api.network.NumenNetwork;
import com.dwinovo.numen.api.network.payload.CourseReviewPayload;
import com.dwinovo.numen.api.network.payload.CoursePausePayload;
import com.dwinovo.numen.api.network.payload.CourseAdminPayload;
import com.dwinovo.numen.api.network.payload.CourseAdminResultPayload;
import com.dwinovo.numen.api.network.payload.CourseGoalEventPayload;
import com.dwinovo.numen.api.network.payload.CourseReviewResultPayload;
import com.dwinovo.numen.api.network.payload.CourseStatePayload;
import com.dwinovo.numen.api.platform.ServerLifecycle;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 课程与自主模式的服务端权威：读取服务端 advancement 进度、统一审核—提交入口、按世界与同伴持久化课程状态、
 * 并把只读镜像推给主人客户端。
 *
 * <p>所有改变课程状态的操作都在服务端线程上串行；唯一完成判据是 {@code AdvancementProgress.isDone()}。
 * 文件提交成功后才替换内存状态并发出下一课通知。
 */
public final class CourseServer {

    private record Loaded(MinecraftServer server, CourseServer service) {}

    private static volatile Loaded current;

    private final MinecraftServer server;
    private final String worldKey;
    private final FileCourseStore store;
    private final ThemeService themes;
    private final Map<UUID, CourseState> states = new ConcurrentHashMap<>();
    private final Object stateLock = new Object();
    private long tickCounter;

    private CourseServer(MinecraftServer server) {
        this.server = server;
        this.worldKey = CompanionRegistry.get(server).worldId();
        Path world = Homes.of(server).world();
        this.store = new FileCourseStore(world);
        this.themes = new ThemeService(world);
        refreshBuiltInThemes();
        loadStates();
    }

    /** 模组初始化时调一次，排在 CompanionRegistry 与 WorldDatabase 之后。 */
    public static void register() {
        ServerLifecycle.onStarting(server -> current = new Loaded(server, new CourseServer(server)));
        ServerLifecycle.onReloaded(server -> {
            Loaded loaded = current;
            if (loaded != null && loaded.server() == server) {
                loaded.service().refreshBuiltInThemes();
            }
        });
        ServerLifecycle.onStopped(() -> {
            current = null;
            Autonomy.clear();
        });
    }

    public static CourseServer of(MinecraftServer server) {
        Loaded loaded = current;
        if (loaded == null || loaded.server() != server) {
            throw new IllegalStateException("The course service is not loaded for this server");
        }
        return loaded.service();
    }

    public static CourseServer find(MinecraftServer server) {
        Loaded loaded = current;
        return loaded != null && loaded.server() == server ? loaded.service() : null;
    }

    private void loadStates() {
        for (UUID companion : CompanionRegistry.get(server).all()) {
            Optional<CourseState> loaded = store.loadSync(worldKey, companion);
            CourseState state = loaded.orElse(null);
            if (state == null) {
                state = CourseState.fresh(worldKey, companion);
            }
            // 重启后曾经 active 的课程默认进入 paused-recovery，不自动重放身体动作。
            if (state.mode == CourseMode.ACTIVE) {
                state.mode = CourseMode.PAUSED_RECOVERY;
            }
            if (state.mode == CourseMode.PAUSED_RECOVERY) {
                Autonomy.setMode(companion, AutonomyMode.PAUSED_RECOVERY);
            } else if (state.mode == CourseMode.PAUSED) {
                Autonomy.setMode(companion, AutonomyMode.PAUSED);
            } else if (state.mode == CourseMode.STOPPED) {
                Autonomy.setMode(companion, AutonomyMode.STOPPED);
            }
            // 作用域不变量:非 ACTIVE 一律没有可用的自治会话;重启时 ACTIVE 已降为恢复态。
            if (state.mode != CourseMode.ACTIVE && !state.autonomySession.isBlank()) {
                state.autonomySession = "";
                store.save(state);
            }
            states.put(companion, state);
        }
    }

    private void refreshBuiltInThemes() {
        List<CourseTheme> built = new ArrayList<>();
        Set<Checker> both = Set.copyOf(EnumSet.of(Checker.ADVANCEMENT, Checker.GOAL_STEWARD));
        try {
            List<Advancement> roots = new ArrayList<>();
            for (Advancement adv : server.getAdvancements().getAllAdvancements()) {
                if (adv.getParent() == null && adv.getDisplay() != null) {
                    roots.add(adv);
                }
            }
            roots.sort(Comparator.comparing(a -> a.getId().toString()));
            for (Advancement root : roots) {
                DisplayInfo display = root.getDisplay();
                String name = display == null ? root.getId().toString()
                        : safe(display.getTitle().getString(), root.getId().toString());
                String desc = display == null ? "" : safe(display.getDescription().getString(), "");
                built.add(CourseTheme.of(root.getId().toString(), name, desc, root.getId().getNamespace(), both, true));
            }
        } catch (RuntimeException e) {
            Constants.LOG.warn("[numen-course] could not enumerate server advancements: {}", e.toString());
        }
        built.add(CourseTheme.of("builtin:building", "Building", "Build something in the world; checked by GoalSteward.",
                "builtin", Set.of(Checker.GOAL_STEWARD), true));
        themes.replaceBuiltIn(built);
    }

    private static String safe(String text, String fallback) {
        return text == null || text.isBlank() ? fallback : text;
    }

    public String worldKey() {
        return worldKey;
    }

    public ThemeService themes() {
        return themes;
    }

    public CourseState state(UUID companion) {
        CourseState state = states.get(companion);
        if (state == null) {
            synchronized (stateLock) {
                state = states.computeIfAbsent(companion, c -> CourseState.fresh(worldKey, c));
            }
        }
        return state;
    }

    /** 复制一份状态用于修改；修改成功后再整体替换，避免审核失败时污染已生效状态。 */
    private static CourseState copy(CourseState state) {
        return CourseState.fromJson(state.toJson(), state.worldKey, UUID.fromString(state.companionUuid));
    }

    // ---- Advancement ----

    public boolean advancementExists(String id) {
        try {
            return id != null && !id.isBlank() && server.getAdvancements().getAdvancement(new ResourceLocation(id)) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 权威读取：服务端注册表 + 这只同伴的 AdvancementProgress.isDone()。 */
    public boolean advancementDone(UUID companion, String advancementId) {
        NumenPlayer body = NumenPlayer.findByUuid(server, companion);
        if (body == null || advancementId == null || advancementId.isBlank()) {
            return false;
        }
        try {
            Advancement adv = server.getAdvancements().getAdvancement(new ResourceLocation(advancementId));
            return adv != null && body.getAdvancements().getOrStartProgress(adv).isDone();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 一个主题下按树的前序遍历排好的 milestones；不是成就主题返回空表。 */
    public List<String> milestones(String themeId) {
        ResourceLocation id;
        try {
            id = new ResourceLocation(themeId);
        } catch (RuntimeException e) {
            return List.of();
        }
        Advancement root = server.getAdvancements().getAdvancement(id);
        if (root == null) {
            return List.of();
        }
        Map<ResourceLocation, List<Advancement>> children = new HashMap<>();
        for (Advancement adv : server.getAdvancements().getAllAdvancements()) {
            if (adv.getParent() != null) {
                children.computeIfAbsent(adv.getParent().getId(), k -> new ArrayList<>()).add(adv);
            }
        }
        children.values().forEach(list -> list.sort(Comparator.comparing(a -> a.getId().toString())));
        List<String> out = new ArrayList<>();
        Deque<Advancement> stack = new ArrayDeque<>();
        Deque<Advancement> visit = new ArrayDeque<>();
        visit.push(root);
        while (!visit.isEmpty()) {
            Advancement adv = visit.pop();
            if (adv.getDisplay() != null) {
                out.add(adv.getId().toString());
            }
            List<Advancement> kids = children.getOrDefault(adv.getId(), List.of());
            for (int i = kids.size() - 1; i >= 0; i--) {
                visit.push(kids.get(i));
            }
        }
        return out;
    }

    /** 主题下在本同伴进度里第一个未完成的 milestone；没有了返回空串。 */
    public String nextMilestone(UUID companion, String themeId) {
        for (String id : milestones(themeId)) {
            if (!advancementDone(companion, id)) {
                return id;
            }
        }
        return "";
    }

    /** 原版主线（界面里的 Minecraft）主题 id 是其根 advancement 的 id，不是 "minecraft:story"。 */
    static final String MINECRAFT_STORY_THEME = "minecraft:story/root";

    /**
     * 默认主题的纯选择：优先原版主线根主题，否则第一个有未完成 milestone 的成就主题。
     * 内置主题的 id 是 advancement 根节点 id；没有未完成 milestone 或不支持成就检查的主题不参与。
     */
    static String pickDefaultTheme(List<CourseTheme> catalog, Predicate<String> hasUnfinishedMilestone) {
        for (CourseTheme theme : catalog) {
            if (MINECRAFT_STORY_THEME.equals(theme.id) && theme.allows(Checker.ADVANCEMENT)
                    && hasUnfinishedMilestone.test(theme.id)) {
                return theme.id;
            }
        }
        for (CourseTheme theme : catalog) {
            if (theme.allows(Checker.ADVANCEMENT) && hasUnfinishedMilestone.test(theme.id)) {
                return theme.id;
            }
        }
        return "";
    }

    /** 当前主题的默认选择：优先原版主线根主题（Minecraft），否则第一个有未完成 milestone 的成就主题。 */
    public String defaultTheme(UUID companion) {
        return pickDefaultTheme(themes.all(), id -> !nextMilestone(companion, id).isBlank());
    }

    /** 当前里程碑的就绪选择：若状态里没有或已完成未确认，保持原值（让 <completed> 显示 true）；只在空白时选下一个。 */
    public void ensureMilestone(UUID companion) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            if (!state.currentMilestoneId.isBlank()) {
                return;
            }
            if (state.themeId.isBlank()) {
                state.themeId = defaultTheme(companion);
            }
            if (state.themeId.isBlank()) {
                return;
            }
            Optional<CourseTheme> theme = themes.find(state.themeId);
            if (theme.isPresent() && theme.get().allows(Checker.ADVANCEMENT)
                    && state.checker == Checker.ADVANCEMENT) {
                state.currentMilestoneId = nextMilestone(companion, state.themeId);
            }
        }
    }

    public String courseXml(UUID companion) {
        CourseState state = state(companion);
        if (state.currentMilestoneId.isBlank()) {
            return "";
        }
        boolean done = advancementDone(companion, state.currentMilestoneId);
        return "<course>\n  <advancement>" + escapeXml(state.currentMilestoneId) + "</advancement>\n"
                + "  <completed>" + done + "</completed>\n</course>";
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    // ---- 审核—提交 ----

    /** 审核结果与随后的权威状态。 */
    public record Outcome(ReviewResult result, String message, String advancementId, long revision, boolean completed,
                          CourseState state) {}

    /** 走同一审核入口；在服务端线程上被调用，结果在服务端线程上回调。 */
    public CompletableFuture<Outcome> review(UUID companion, String advancementId, long revision) {
        CourseState snapshot = state(companion);
        boolean exists = advancementExists(advancementId);
        boolean done = exists && advancementDone(companion, advancementId);
        CourseRules.Decision decision = CourseRules.precheck(snapshot, advancementId, revision, exists, done);
        if (decision.result() != null) {
            return CompletableFuture.completedFuture(outcome(decision.result(), decision.message(), snapshot, false));
        }
        CourseState next = copy(snapshot);
        next.lastConfirmedReview = new CourseState.LastConfirmedReview();
        next.lastConfirmedReview.advancementId = advancementId;
        next.lastConfirmedReview.revision = snapshot.curriculumRevision;
        next.curriculumRevision = snapshot.curriculumRevision + 1;
        String nextMilestone = nextMilestone(companion, snapshot.themeId);
        next.currentMilestoneId = nextMilestone;
        if (nextMilestone.isBlank()) {
            // 主题下全部完成：保留已确认状态，暂停自动推进，等待主人选择新主题或恢复。
            next.mode = CourseMode.PAUSED;
        }
        normalizeAutonomyScope(next, snapshot.mode);
        String message = nextMilestone.isBlank()
                ? "Milestone confirmed; this theme has no unfinished milestones left, so autonomous progress is paused."
                : "Milestone confirmed. The next milestone is " + nextMilestone + ".";
        return store.save(next).thenApplyAsync(committed -> {
            if (!committed) {
                CourseState current = state(companion);
                return outcome(ReviewResult.ERROR,
                        "The course state could not be saved; the old state is kept and progress is paused.", current, false);
            }
            synchronized (stateLock) {
                CourseState current = state(companion);
                if (current.curriculumRevision != snapshot.curriculumRevision
                        || !advancementId.equals(current.currentMilestoneId)) {
                    return outcome(ReviewResult.STALE,
                            "The course changed while this confirmation was being saved.", current, false);
                }
                states.put(companion, next);
                Autonomy.setMode(companion, autonomyOf(next.mode));
                pushState(companion);
                return outcome(ReviewResult.CONFIRMED, message, next, true);
            }
        }, server).exceptionally(ex -> outcome(ReviewResult.ERROR,
                "The course state could not be saved: " + rootMessage(ex), state(companion), false));
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    private Outcome outcome(ReviewResult result, String message, CourseState state, boolean completed) {
        return new Outcome(result, message, state.currentMilestoneId, state.curriculumRevision,
                completed || advancementDone(state.companion(), state.currentMilestoneId), state);
    }

    public static void reviewFromClient(CourseReviewPayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CourseServer cs = find(server);
        if (cs == null) {
            return;
        }
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        if (entry == null || !entry.owner().equals(player.getUUID())) {
            NumenNetwork.sendToPlayer(player, new CourseReviewResultPayload(p.companion(), p.requestId(),
                    ReviewResult.ERROR.name(), "Only the companion's owner can review its course.",
                    "", 0L, false, ""));
            return;
        }
        cs.review(p.companion(), p.advancementId(), p.curriculumRevision()).thenAccept(outcome -> {
            CourseState state = cs.state(p.companion());
            NumenNetwork.sendToPlayer(player, new CourseReviewResultPayload(p.companion(), p.requestId(),
                    outcome.result().name(), outcome.message(), state.currentMilestoneId,
                    state.curriculumRevision, outcome.completed(), cs.courseXml(p.companion())));
        });
    }

    /** 主人客户端报告课程需要暂停；保留课程状态，等待主人显式恢复。 */
    public static void pauseFromClient(CoursePausePayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CourseServer cs = find(server);
        if (cs == null) {
            return;
        }
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        if (entry == null || !entry.owner().equals(player.getUUID())) {
            return;
        }
        cs.setModeAndCommit(p.companion(), CourseMode.PAUSED_RECOVERY);
        Constants.LOG.info("[numen-course] {} paused after client report from {}: {}", p.companion(),
                player.getName().getString(), p.reason());
    }

    // ---- 模式与推送 ----

    public static AutonomyMode autonomyOf(CourseMode mode) {
        return switch (mode) {
            case ACTIVE -> AutonomyMode.ACTIVE;
            case PAUSED -> AutonomyMode.PAUSED;
            case STOPPED -> AutonomyMode.STOPPED;
            case PAUSED_RECOVERY -> AutonomyMode.PAUSED_RECOVERY;
            case DISABLED -> AutonomyMode.OFF;
        };
    }

    /**
     * 维护作用域不变量:非 ACTIVE 清空;进入 ACTIVE 时若原来不是 ACTIVE 或没有 token 就签发新的。
     * ACTIVE→ACTIVE 的普通更新(例如 Goal 判定、里程碑确认)保留原 token,不偷偷开启新会话。
     */
    private static void normalizeAutonomyScope(CourseState next, CourseMode previousMode) {
        if (next.mode != CourseMode.ACTIVE) {
            next.autonomySession = "";
        } else if (previousMode != CourseMode.ACTIVE
                || next.autonomySession == null || next.autonomySession.isBlank()) {
            next.autonomySession = UUID.randomUUID().toString();
        }
    }

    /** 这个 token 是不是这只同伴此刻有效的自治会话。没有标记的事件不调用这里。 */
    public boolean acceptsAutonomyScope(UUID companion, String session) {
        if (session == null || session.isBlank()) {
            return true;
        }
        CourseState state = state(companion);
        return state.mode == CourseMode.ACTIVE && session.equals(state.autonomySession);
    }

    /** 这只同伴此刻的自治会话 token;不是 ACTIVE 或没开是空串。 */
    public String autonomySession(UUID companion) {
        CourseState state = state(companion);
        return state.mode == CourseMode.ACTIVE ? state.autonomySession : "";
    }

    /**
     * 主人在 ACTIVE 自治会话中按了停止:保留模式与原生停牌,但旧会话的产物一律作废。
     * 换一个新 token,让之后的自治工作(如果还能开始)有可用的新会话,不会重新接受旧 token 的事件。
     */
    public void rotateAutonomySession(UUID companion, String reason) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            if (state.mode != CourseMode.ACTIVE) {
                return;
            }
            CourseState next = copy(state);
            next.autonomySession = UUID.randomUUID().toString();
            states.put(companion, next);
            store.save(next);
            pushState(companion);
            Constants.LOG.info("[numen-course] {} rotated the autonomy session ({})", companion, reason);
        }
    }

    /** 非 ACTIVE 状态不该带 token;删除当前主题等管理动作强制收口,防止旧来源继续有效。 */
    private void closeStaleAutonomyScope(UUID companion, String reason) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            if (state.mode != CourseMode.ACTIVE && !state.autonomySession.isBlank()) {
                CourseState next = copy(state);
                next.autonomySession = "";
                states.put(companion, next);
                store.save(next);
                pushState(companion);
                Constants.LOG.info("[numen-course] {} closed a stale autonomy session ({})", companion, reason);
            }
        }
    }

    /** 设置课程/自主模式并持久化；内存立即可见。 */
    public CourseState setMode(UUID companion, CourseMode mode) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            CourseState next = copy(state);
            next.mode = mode;
            if (mode == CourseMode.ACTIVE) {
                ensureMilestoneLocked(next, companion);
            }
            normalizeAutonomyScope(next, state.mode);
            states.put(companion, next);
            Autonomy.setMode(companion, autonomyOf(mode));
            store.save(next);
            return next;
        }
    }

    public CourseState setModeAndCommit(UUID companion, CourseMode mode) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            CourseState next = copy(state);
            next.mode = mode;
            if (mode == CourseMode.ACTIVE) {
                ensureMilestoneLocked(next, companion);
            }
            normalizeAutonomyScope(next, state.mode);
            states.put(companion, next);
            Autonomy.setMode(companion, autonomyOf(mode));
            store.save(next);
            pushState(companion);
            return next;
        }
    }

    private void ensureMilestoneLocked(CourseState state, UUID companion) {
        if (state.themeId.isBlank()) {
            state.themeId = defaultTheme(companion);
        }
        if (state.themeId.isBlank()) {
            return;
        }
        Optional<CourseTheme> theme = themes.find(state.themeId);
        if (theme.isPresent()) {
            if (state.checker == null || !theme.get().allows(state.checker)) {
                state.checker = theme.get().allows(Checker.ADVANCEMENT) ? Checker.ADVANCEMENT : Checker.GOAL_STEWARD;
            }
        }
        if (state.checker == Checker.ADVANCEMENT && state.currentMilestoneId.isBlank()) {
            state.currentMilestoneId = nextMilestone(companion, state.themeId);
        }
    }

    /** 当前主题/检查方式的持久设置（主题 UI 与切换主题）。 */
    public CourseState chooseTheme(UUID companion, String themeId, Checker checker, boolean autonomousActive) {
        if (autonomousActive) {
            throw new IllegalStateException("autonomous mode is active; exit it before changing themes");
        }
        Optional<CourseTheme> theme = themes.find(themeId);
        if (theme.isEmpty()) {
            throw new IllegalArgumentException("unknown theme " + themeId);
        }
        if (checker != null && !theme.get().allows(checker)) {
            throw new IllegalArgumentException("theme " + themeId + " does not allow checker " + checker);
        }
        synchronized (stateLock) {
            CourseState next = copy(state(companion));
            next.themeId = themeId;
            if (checker != null) {
                next.checker = checker;
            } else if (!theme.get().allows(next.checker)) {
                next.checker = theme.get().allows(Checker.ADVANCEMENT) ? Checker.ADVANCEMENT : Checker.GOAL_STEWARD;
            }
            next.currentMilestoneId = next.checker == Checker.ADVANCEMENT
                    ? nextMilestone(companion, themeId) : "";
            next.curriculumRevision++;
            normalizeAutonomyScope(next, state(companion).mode);
            states.put(companion, next);
            store.save(next);
            pushState(companion);
            return next;
        }
    }

    public void pushState(UUID companion) {
        CourseState state = state(companion);
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(companion);
        if (entry == null) {
            return;
        }
        ServerPlayer owner = server.getPlayerList().getPlayer(entry.owner());
        if (owner == null) {
            return;
        }
        boolean done = !state.currentMilestoneId.isBlank() && advancementDone(companion, state.currentMilestoneId);
        NumenNetwork.sendToPlayer(owner, new CourseStatePayload(companion, worldKey, state.mode.name(),
                state.themeId, state.checker.name(), state.currentMilestoneId, state.curriculumRevision, done,
                courseXml(companion), state.completedGoalCount, state.notMetCheckCount, state.autonomySession));
    }

    /** 服务端每刻调一次；每 100 刻(5 秒)静默检查一次已加载的活跃成就课程，发现 isDone() 未申报就推镜像。 */
    public static void tick(MinecraftServer server) {
        CourseServer cs = find(server);
        if (cs != null) {
            cs.periodicCheck();
        }
    }

    private void periodicCheck() {
        if (++tickCounter % 100 != 0) {
            return;
        }
        for (UUID companion : CompanionRegistry.get(server).all()) {
            CourseState state = states.get(companion);
            if (state == null || state.mode != CourseMode.ACTIVE || state.checker != Checker.ADVANCEMENT
                    || state.currentMilestoneId.isBlank()) {
                continue;
            }
            if (advancementDone(companion, state.currentMilestoneId)) {
                pushState(companion);
            }
        }
    }

    // ---- 主题管理与课程状态 UI ----

    /** 主题目录 + 当前课程的 JSON，供主题 UI 与测试使用。 */
    public JsonObject adminView(UUID companion) {
        CourseState state = state(companion);
        JsonObject out = new JsonObject();
        out.addProperty("mode", state.mode.name());
        out.addProperty("autonomous", state.mode != CourseMode.DISABLED);
        out.addProperty("editable", state.mode == CourseMode.DISABLED);
        out.addProperty("themeId", state.themeId);
        out.addProperty("checker", state.checker.name());
        out.addProperty("currentMilestoneId", state.currentMilestoneId);
        out.addProperty("curriculumRevision", state.curriculumRevision);
        out.addProperty("completed", !state.currentMilestoneId.isBlank()
                && advancementDone(companion, state.currentMilestoneId));
        out.addProperty("completedGoalCount", state.completedGoalCount);
        out.addProperty("notMetCheckCount", state.notMetCheckCount);
        JsonArray arr = new JsonArray();
        for (CourseTheme t : themes.all()) {
            arr.add(t.toJson());
        }
        out.add("themes", arr);
        return out;
    }

    /** 一次主题/课程 UI 操作：权限与模式校验在这里做，返回给 UI 的答复统一是 JSON。 */
    public JsonObject admin(UUID companion, String op, String json) {
        JsonObject body = new JsonObject();
        if (json != null && !json.isBlank()) {
            try {
                JsonElement parsed = JsonParser.parseString(json);
                if (parsed.isJsonObject()) {
                    body = parsed.getAsJsonObject();
                }
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("invalid request JSON");
            }
        }
        synchronized (stateLock) {
            ensureMilestone(companion);
            CourseState state = state(companion);
            boolean autonomousOn = state.mode != CourseMode.DISABLED;
            switch (op == null ? "" : op) {
                case "state", "get" -> {
                    return adminView(companion);
                }
                case "addTheme" -> {
                    String name = str(body, "name");
                    if (name.isBlank()) {
                        throw new IllegalArgumentException("theme name is required");
                    }
                    themes.addCustom(name, str(body, "description"), str(body, "source"),
                            checkers(body.get("checkers")), autonomousOn);
                }
                case "updateTheme" -> themes.updateCustom(str(body, "id"), str(body, "name"),
                        str(body, "description"), checkerOrNull(body.get("checker")), autonomousOn);
                case "deleteTheme" -> {
                    String id = str(body, "id");
                    boolean current = id.equals(state.themeId);
                    themes.deleteCustom(id, autonomousOn);
                    if (current) {
                        closeStaleAutonomyScope(companion, "current theme deleted");
                    }
                }
                case "selectTheme" -> {
                    String themeId = str(body, "themeId");
                    Checker checker = checkerOrNull(body.get("checker"));
                    chooseTheme(companion, themeId, checker, autonomousOn);
                }
                default -> throw new IllegalArgumentException("unknown course admin op: " + op);
            }
            return adminView(companion);
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static Checker checkerOrNull(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        try {
            return Checker.valueOf(el.getAsString());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("unknown checker: " + el.getAsString());
        }
    }

    private static Set<Checker> checkers(JsonElement el) {
        Set<Checker> out = EnumSet.noneOf(Checker.class);
        if (el != null && el.isJsonArray()) {
            for (JsonElement e : el.getAsJsonArray()) {
                Checker c = checkerOrNull(e);
                if (c != null) {
                    out.add(c);
                }
            }
        }
        if (out.isEmpty()) {
            out.add(Checker.GOAL_STEWARD);
        }
        return out;
    }

    public static void adminFromClient(CourseAdminPayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CourseServer cs = find(server);
        if (cs == null) {
            return;
        }
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        boolean owner = entry != null && entry.owner().equals(player.getUUID());
        boolean admin = player.hasPermissions(4) || server.isSingleplayerOwner(player.getGameProfile());
        if (entry == null || (!owner && !admin)) {
            NumenNetwork.sendToPlayer(player, new CourseAdminResultPayload(p.companion(), p.requestId(), false,
                    "not authorized for this companion", ""));
            return;
        }
        try {
            JsonObject result = cs.admin(p.companion(), p.op(), p.json());
            NumenNetwork.sendToPlayer(player, new CourseAdminResultPayload(p.companion(), p.requestId(), true, "",
                    result.toString()));
        } catch (IllegalArgumentException | IllegalStateException refused) {
            NumenNetwork.sendToPlayer(player, new CourseAdminResultPayload(p.companion(), p.requestId(), false,
                    refused.getMessage(), ""));
        } catch (RuntimeException failed) {
            NumenNetwork.sendToPlayer(player, new CourseAdminResultPayload(p.companion(), p.requestId(), false,
                    "course admin failed: " + failed.getMessage(), ""));
        }
    }

    // ---- 开放主题 GoalSteward 计数 ----

    public static final int GOAL_MET_TO_SWITCH = 5;
    public static final int NOT_MET_TO_SWITCH = 30;

    /** 应用一次开放主题事件：CREATED 开始新 Goal 生命周期，MET/NOT_MET 计数并在阈值切题，CLEARED 暂停待恢复。 */
    public CourseState applyGoalEvent(UUID companion, String kind, long sequence, String objective) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            if (state.mode != CourseMode.ACTIVE || state.checker != Checker.GOAL_STEWARD) {
                return state;
            }
            String k = kind == null ? "" : kind;
            if ("CREATED".equals(k)) {
                CourseState next = copy(state);
                next.currentGoalId = "goal-" + sequence;
                next.curriculumRevision++;
                normalizeAutonomyScope(next, state.mode);
                states.put(companion, next);
                store.save(next);
                pushState(companion);
                return next;
            }
            if (!"MET".equals(k) && !"NOT_MET".equals(k) && !"CLEARED".equals(k)) {
                return state;
            }
            if (sequence <= state.lastAppliedVerdictRevision && !"CLEARED".equals(k)) {
                return state;
            }
            CourseState next = copy(state);
            if ("CLEARED".equals(k)) {
                next.lastAppliedVerdictRevision = Math.max(next.lastAppliedVerdictRevision, sequence);
                next.currentGoalId = "";
                next.mode = CourseMode.PAUSED_RECOVERY;
                next.curriculumRevision++;
                normalizeAutonomyScope(next, state.mode);
                states.put(companion, next);
                Autonomy.setMode(companion, AutonomyMode.PAUSED_RECOVERY);
                store.save(next);
                pushState(companion);
                return next;
            }
            next.lastAppliedVerdictRevision = sequence;
            if ("MET".equals(k)) {
                next.completedGoalCount++;
                if (next.completedGoalCount >= GOAL_MET_TO_SWITCH) {
                    switchGoalTheme(next);
                } else {
                    next.curriculumRevision++;
                    next.currentGoalId = "";
                }
            } else {
                next.notMetCheckCount++;
                if (next.notMetCheckCount >= NOT_MET_TO_SWITCH) {
                    switchGoalTheme(next);
                }
            }
            normalizeAutonomyScope(next, state.mode);
            states.put(companion, next);
            store.save(next);
            pushState(companion);
            return next;
        }
    }

    private void switchGoalTheme(CourseState next) {
        List<CourseTheme> allThemes = themes.all();
        String current = next.themeId;
        String picked = "";
        boolean after = false;
        for (CourseTheme t : allThemes) {
            if (t.id.equals(current)) {
                after = true;
                continue;
            }
            if (after && t.allows(Checker.GOAL_STEWARD)) {
                picked = t.id;
                break;
            }
        }
        if (picked.isBlank()) {
            for (CourseTheme t : allThemes) {
                if (t.allows(Checker.GOAL_STEWARD)) {
                    picked = t.id;
                    break;
                }
            }
        }
        if (!picked.isBlank()) {
            next.themeId = picked;
        }
        next.checker = Checker.GOAL_STEWARD;
        next.currentMilestoneId = "";
        next.currentGoalId = "";
        next.completedGoalCount = 0;
        next.notMetCheckCount = 0;
        next.curriculumRevision++;
    }

    public static void goalEventFromClient(CourseGoalEventPayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CourseServer cs = find(server);
        if (cs == null) {
            return;
        }
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        if (entry == null || !entry.owner().equals(player.getUUID())) {
            return;
        }
        cs.applyGoalEvent(p.companion(), p.kind(), p.sequence(), p.objective());
    }

    /** 主人客户端坐上/离开时调用：active 状态在重连后需要显式恢复。 */
    public void onClientPresenceChanged(UUID companion, boolean present) {
        if (!present) {
            return;
        }
        synchronized (stateLock) {
            CourseState state = state(companion);
            if (state.mode == CourseMode.ACTIVE) {
                CourseState next = copy(state);
                next.mode = CourseMode.PAUSED_RECOVERY;
                normalizeAutonomyScope(next, state.mode);
                states.put(companion, next);
                Autonomy.setMode(companion, AutonomyMode.PAUSED_RECOVERY);
                store.save(next);
            }
            pushState(companion);
        }
    }
}
