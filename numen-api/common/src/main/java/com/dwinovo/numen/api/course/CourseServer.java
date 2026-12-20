package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.Constants;
import com.dwinovo.numen.api.autonomy.Autonomy;
import com.dwinovo.numen.api.autonomy.AutonomyMode;
import com.dwinovo.numen.api.entity.CompanionRegistry;
import com.dwinovo.numen.api.entity.NumenPlayer;
import com.dwinovo.numen.api.home.Homes;
import com.dwinovo.numen.api.network.NumenNetwork;
import com.dwinovo.numen.api.network.payload.CourseAdminPayload;
import com.dwinovo.numen.api.network.payload.CourseAdminResultPayload;
import com.dwinovo.numen.api.network.payload.CourseGoalEventPayload;
import com.dwinovo.numen.api.network.payload.CoursePausePayload;
import com.dwinovo.numen.api.network.payload.CourseReviewPayload;
import com.dwinovo.numen.api.network.payload.CourseReviewResultPayload;
import com.dwinovo.numen.api.network.payload.CourseRunPayload;
import com.dwinovo.numen.api.network.payload.CourseRunResultPayload;
import com.dwinovo.numen.api.network.payload.CourseSelectMilestonePayload;
import com.dwinovo.numen.api.network.payload.CourseSelectResultPayload;
import com.dwinovo.numen.api.network.payload.CourseStatePayload;
import com.dwinovo.numen.api.platform.ServerLifecycle;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 课程与自主模式的服务端权威适配层：从服务端 advancement 注册表与身体读取权威进度、把规则计算交给
 * {@link CourseDirector}，并负责文件持久化、网络回执与只读镜像推送。运行态与状态序列化不在这里。
 */
public final class CourseServer {

    private record Loaded(MinecraftServer server, CourseServer service) {}

    private static volatile Loaded current;

    private final MinecraftServer server;
    private final String worldKey;
    private final FileCourseStore store;
    private final ThemeService themes;
    private volatile CourseTree tree = CourseTree.empty();
    private final Map<String, String> advancementNames = new ConcurrentHashMap<>();
    private final Map<String, String> advancementDescriptions = new ConcurrentHashMap<>();
    private final CourseDirector director;

    private CourseServer(MinecraftServer server) {
        this.server = server;
        this.worldKey = CompanionRegistry.get(server).worldId();
        Path world = Homes.of(server).world();
        this.store = new FileCourseStore(world);
        this.themes = new ThemeService(world);
        refreshBuiltInThemes();
        this.director = new CourseDirector(new CourseDirector.World() {
            @Override
            public String worldKey() {
                return CourseServer.this.worldKey;
            }

            @Override
            public boolean advancementExists(String id) {
                return CourseServer.this.advancementExists(id);
            }

            @Override
            public boolean advancementDone(UUID companion, String id) {
                return CourseServer.this.advancementDone(companion, id);
            }

            @Override
            public CourseTree tree() {
                return CourseServer.this.tree;
            }

            @Override
            public List<CourseTheme> themes() {
                return CourseServer.this.themes.all();
            }

            @Override
            public String themeName(String id) {
                return themes.find(id).map(t -> t.name).orElse(id);
            }

            @Override
            public String advancementName(String id) {
                return advancementNames.getOrDefault(id, id);
            }

            @Override
            public String advancementDescription(String id) {
                return advancementDescriptions.getOrDefault(id, "");
            }

            @Override
            public void notifyOwner(UUID companion, String message) {
                CourseServer.this.notifyOwner(companion, message);
            }
        }, new CourseDirector.Sink() {
            @Override
            public boolean save(CourseState state) {
                try {
                    return Boolean.TRUE.equals(store.save(state).join());
                } catch (RuntimeException e) {
                    Constants.LOG.error("[numen-course] could not save the course of {}: {}", state.companionUuid,
                            rootMessage(e));
                    return false;
                }
            }

            @Override
            public void publish(CourseState state) {
                pushState(state.companion());
            }

            @Override
            public void autonomyMode(UUID companion, CourseMode mode) {
                Autonomy.setMode(companion, autonomyOf(mode));
            }
        });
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
            Loaded loaded = current;
            if (loaded != null) {
                loaded.service().director.onServerStopping();
                loaded.service().director.shutdown();
            }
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
                store.save(state).join();
            }
            director.install(state);
        }
    }

    private void refreshBuiltInThemes() {
        List<CourseTheme> built = new ArrayList<>();
        List<CourseTree.Node> nodes = new ArrayList<>();
        advancementNames.clear();
        advancementDescriptions.clear();
        Set<Checker> both = Set.copyOf(EnumSet.of(Checker.ADVANCEMENT, Checker.GOAL_STEWARD));
        try {
            List<Advancement> roots = new ArrayList<>();
            for (Advancement adv : server.getAdvancements().getAllAdvancements()) {
                DisplayInfo display = adv.getDisplay();
                String id = adv.getId().toString();
                String parent = adv.getParent() == null ? "" : adv.getParent().getId().toString();
                boolean visible = display != null && !adv.getId().getPath().startsWith("recipes/");
                int score = visible ? CourseFlow.scoreForFrame(display.getFrame().getName()) : 0;
                nodes.add(new CourseTree.Node(id, parent, score, visible));
                if (visible) {
                    advancementNames.put(id, safe(display.getTitle().getString(), id));
                    advancementDescriptions.put(id, safe(display.getDescription().getString(), ""));
                }
                if (adv.getParent() == null && display != null) {
                    roots.add(adv);
                }
            }
            roots.sort(Comparator.comparing(a -> a.getId().toString()));
            for (Advancement root : roots) {
                String name = advancementNames.getOrDefault(root.getId().toString(), root.getId().toString());
                String desc = advancementDescriptions.getOrDefault(root.getId().toString(), "");
                built.add(CourseTheme.of(root.getId().toString(), name, desc, root.getId().getNamespace(), both, true));
            }
        } catch (RuntimeException e) {
            Constants.LOG.warn("[numen-course] could not enumerate server advancements: {}", e.toString());
        }
        tree = new CourseTree(nodes);
        built.add(CourseTheme.of("builtin:building", "Building", "Build something in the world; checked by GoalSteward.",
                "builtin", Set.of(Checker.GOAL_STEWARD), true));
        themes.replaceBuiltIn(built);
    }

    private static String safe(String text, String fallback) {
        return text == null || text.isBlank() ? fallback : text;
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    public String worldKey() {
        return worldKey;
    }

    public ThemeService themes() {
        return themes;
    }

    public CourseState state(UUID companion) {
        return director.state(companion);
    }

    // ---- Advancement 查询 ----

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

    /** 一个主题下按树的前序遍历排好的可见 milestones。 */
    public List<String> milestones(String themeId) {
        return tree.visibleInTheme(themeId);
    }

    /** 主题下第一个未完成的可见 milestone；没有了返回空串。 */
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
        return director.defaultTheme(companion);
    }

    public void ensureMilestone(UUID companion) {
        director.ensureMilestone(companion);
    }

    // ---- 审核—提交（网络入口） ----

    /** 走同一审核入口；结果在服务端线程上回调。 */
    public CompletableFuture<CourseDirector.Outcome> review(UUID companion, String advancementId, long revision) {
        return CompletableFuture.completedFuture(director.review(companion, advancementId, revision));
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

    /** 主人客户端报告课程需要暂停；先结算监听窗口并丢弃运行态，再保留课程状态等待显式恢复。 */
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
        cs.notifyOwner(p.companion(), entry.name() + ": autonomous course paused: " + p.reason());
        Constants.LOG.info("[numen-course] {} paused after client report from {}: {}", p.companion(),
                player.getName().getString(), p.reason());
    }

    // ---- 完整 run 事件与独立选题提交（网络入口） ----

    public static void runEventFromClient(CourseRunPayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CourseServer cs = find(server);
        if (cs == null) {
            return;
        }
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        if (entry == null || !entry.owner().equals(player.getUUID())) {
            return;
        }
        CourseDirector.RunDecision decision = cs.director.runEvent(p.companion(), p.kind(), p.themeVisitId(),
                p.curriculumRevision());
        if (decision != null) {
            NumenNetwork.sendToPlayer(player, new CourseRunResultPayload(p.companion(), p.requestId(),
                    decision.action(), decision.message()));
        }
    }

    public static void selectMilestoneFromClient(CourseSelectMilestonePayload p, ServerPlayer player) {
        MinecraftServer server = player.server;
        CourseServer cs = find(server);
        if (cs == null) {
            return;
        }
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(p.companion());
        if (entry == null || !entry.owner().equals(player.getUUID())) {
            return;
        }
        CourseDirector.SelectDecision decision = cs.director.selectMilestone(p.companion(), p.selectionId(),
                p.advancementId(), p.curriculumRevision());
        CourseState state = cs.state(p.companion());
        NumenNetwork.sendToPlayer(player, new CourseSelectResultPayload(p.companion(), p.requestId(),
                p.selectionId(), decision.result(), decision.message(), state.currentMilestoneId,
                state.curriculumRevision,
                !state.currentMilestoneId.isBlank() && cs.advancementDone(p.companion(), state.currentMilestoneId),
                cs.courseXml(p.companion())));
    }

    // ---- 模式、作用域与推送 ----

    public static AutonomyMode autonomyOf(CourseMode mode) {
        return switch (mode) {
            case ACTIVE -> AutonomyMode.ACTIVE;
            case PAUSED -> AutonomyMode.PAUSED;
            case STOPPED -> AutonomyMode.STOPPED;
            case PAUSED_RECOVERY -> AutonomyMode.PAUSED_RECOVERY;
            case DISABLED -> AutonomyMode.OFF;
        };
    }

    public boolean acceptsAutonomyScope(UUID companion, String session) {
        return director.acceptsAutonomyScope(companion, session);
    }

    public String autonomySession(UUID companion) {
        return director.autonomySession(companion);
    }

    public void rotateAutonomySession(UUID companion, String reason) {
        director.rotateAutonomySession(companion, reason);
        Constants.LOG.info("[numen-course] {} rotated the autonomy session ({})", companion, reason);
    }

    public CourseState setMode(UUID companion, CourseMode mode) {
        return director.setMode(companion, mode);
    }

    public CourseState setModeAndCommit(UUID companion, CourseMode mode) {
        return director.setModeAndCommit(companion, mode);
    }

    public CourseState chooseTheme(UUID companion, String themeId, Checker checker, boolean autonomousActive) {
        return director.chooseTheme(companion, themeId, checker, autonomousActive);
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
        int remaining = state.checker == Checker.ADVANCEMENT && director.isAchievementTheme(state.themeId)
                ? director.remainingScore(companion, state) : 0;
        CourseMilestoneSelection.Request selection = director.pendingSelection(companion);
        String selectionJson = selection != null && state.mode == CourseMode.ACTIVE
                ? CourseMilestoneSelection.toJson(selection) : "";
        NumenNetwork.sendToPlayer(owner, new CourseStatePayload(companion, worldKey, state.mode.name(),
                state.themeId, state.checker.name(), state.currentMilestoneId, state.curriculumRevision, done,
                courseXml(companion), state.completedGoalCount, state.notMetCheckCount, state.autonomySession,
                state.themeVisitId, state.themeScore, state.effectiveThreshold, remaining,
                List.copyOf(state.failedMilestones), state.stagnantRuns, selectionJson));
    }

    /** 服务端每刻调一次；规则引擎每 100 刻做一次扫描/兜底检测。 */
    public static void tick(MinecraftServer server) {
        CourseServer cs = find(server);
        if (cs != null) {
            cs.director.tick();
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
        out.addProperty("themeVisitId", state.themeVisitId);
        out.addProperty("themeScore", state.themeScore);
        out.addProperty("effectiveThreshold", state.effectiveThreshold);
        out.addProperty("remainingScore", director.remainingScore(companion, state));
        out.addProperty("stagnantRuns", state.stagnantRuns);
        JsonArray failed = new JsonArray();
        state.failedMilestones.forEach(failed::add);
        out.add("failedMilestones", failed);
        CourseMilestoneSelection.Request selection = director.pendingSelection(companion);
        if (selection != null) {
            out.add("pendingSelection", selection.toJson());
        }
        CourseDirector.TransitionKind transition = director.pendingTransitionKind(companion);
        if (transition != null) {
            out.addProperty("pendingTransition", transition.name());
        }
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
        synchronized (director) {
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
                        director.clearRuntime(companion);
                        director.closeStaleAutonomyScope(companion);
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
        return director.applyGoalEvent(companion, kind, sequence, objective);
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
        director.onClientPresenceChanged(companion, present);
    }

    // ---- 提示词片段与通知 ----

    public String courseXml(UUID companion) {
        return director.courseXml(companion);
    }

    private void notifyOwner(UUID companion, String message) {
        CompanionRegistry.Entry entry = CompanionRegistry.get(server).find(companion);
        if (entry == null) {
            Constants.LOG.warn("[numen-course] {}", message);
            return;
        }
        ServerPlayer owner = server.getPlayerList().getPlayer(entry.owner());
        if (owner != null) {
            owner.sendSystemMessage(Component.literal(message));
        }
        Constants.LOG.info("[numen-course] {}", message);
    }
}
