package com.dwinovo.numen.api.course;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 固定成就主题积分制课程的服务端规则引擎（不依赖 Minecraft 类，可用单测覆盖）。
 *
 * <p>所有改变课程状态的操作按同伴串行；权威进度由 {@link World} 提供（服务端读取
 * {@code AdvancementProgress.isDone()}）。持久化与状态镜像由 {@link Sink} 负责：只有保存成功后才替换内存状态并推送。
 * 运行态的 pendingTransition、待选题与在飞 run 只在本对象内存里，不持久化（Q8）。
 */
public final class CourseDirector {

    /** 规则引擎看到的世界。 */
    public interface World {
        String worldKey();

        boolean advancementExists(String id);

        boolean advancementDone(UUID companion, String id);

        CourseTree tree();

        List<CourseTheme> themes();

        String themeName(String id);

        String advancementName(String id);

        String advancementDescription(String id);

        void notifyOwner(UUID companion, String message);
    }

    /** 持久化与副作用。 */
    public interface Sink {
        boolean save(CourseState state);

        void publish(CourseState state);

        void autonomyMode(UUID companion, CourseMode mode);
    }

    public record Outcome(ReviewResult result, String message, String advancementId, long revision, boolean completed,
                          CourseState state) {}

    public record RunDecision(String action, String message) {}

    public record SelectDecision(String result, String message) {}

    public enum TransitionKind { SWITCH_THEME, SELECT_NEXT_MILESTONE }

    public enum TransitionSource { MAIN, FALLBACK }

    private record PendingTransition(TransitionKind kind, String targetId, long themeVisitId, long revision,
                                     TransitionSource source) {}

    private record Selection(CourseMilestoneSelection.Request request) {}

    private static final class RunTrack {
        final long visitId;
        final int startScore;

        RunTrack(long visitId, int startScore) {
            this.visitId = visitId;
            this.startScore = startScore;
        }
    }

    private final World world;
    private final Sink sink;
    private final Map<UUID, CourseState> states = new ConcurrentHashMap<>();
    private final Object stateLock = new Object();
    private long tickCounter;
    private final Map<UUID, PendingTransition> pendingTransitions = new ConcurrentHashMap<>();
    private final Map<UUID, Selection> pendingSelections = new ConcurrentHashMap<>();
    private final Map<UUID, RunTrack> runTracks = new ConcurrentHashMap<>();

    public CourseDirector(World world, Sink sink) {
        this.world = world;
        this.sink = sink;
    }

    public void install(CourseState state) {
        states.put(UUID.fromString(state.companionUuid), state);
    }

    public void shutdown() {
        pendingTransitions.clear();
        pendingSelections.clear();
        runTracks.clear();
    }

    /** 停服前：对仍在 ACTIVE 的课程做最终权威扫描并丢弃运行态；文件保留 ACTIVE，下次启动按原流程降为 PAUSED_RECOVERY。 */
    public void onServerStopping() {
        synchronized (stateLock) {
            for (UUID companion : new ArrayList<>(states.keySet())) {
                CourseState state = state(companion);
                if (state.mode == CourseMode.ACTIVE) {
                    CourseState next = copy(state);
                    if (next.checker == Checker.ADVANCEMENT && isAchievementRoot(next.themeId)) {
                        scanInto(next, companion);
                    }
                    clearRuntimeForCompanion(companion);
                    commit(companion, next, false);
                } else {
                    clearRuntimeForCompanion(companion);
                }
            }
        }
    }

    public CourseState state(UUID companion) {
        CourseState state = states.get(companion);
        if (state == null) {
            synchronized (stateLock) {
                state = states.computeIfAbsent(companion, c -> CourseState.fresh(world.worldKey(), c));
            }
        }
        return state;
    }

    private static CourseState copy(CourseState state) {
        CourseState copy = CourseState.fromJson(state.toJson(), state.worldKey, UUID.fromString(state.companionUuid));
        if (copy == null) {
            throw new IllegalStateException("course state is not schema v" + CourseState.SCHEMA_VERSION);
        }
        return copy;
    }

    private Predicate<String> done(UUID companion) {
        return id -> world.advancementDone(companion, id);
    }

    private boolean isAchievementRoot(String themeId) {
        return world.tree().isAchievementRoot(themeId);
    }

    public String defaultTheme(UUID companion) {
        Predicate<String> done = done(companion);
        return CourseServer.pickDefaultTheme(world.themes(),
                id -> isAchievementRoot(id) && world.tree().remainingScore(id, done) > 0);
    }

    public int remainingScore(UUID companion, CourseState state) {
        if (state.checker != Checker.ADVANCEMENT || !isAchievementRoot(state.themeId)) {
            return 0;
        }
        return world.tree().remainingScore(state.themeId, done(companion));
    }

    public int remainingScore(UUID companion) {
        return remainingScore(companion, state(companion));
    }

    public boolean isAchievementTheme(String themeId) {
        return isAchievementRoot(themeId);
    }

    public CourseMilestoneSelection.Request pendingSelection(UUID companion) {
        Selection selection = pendingSelections.get(companion);
        return selection == null ? null : selection.request();
    }

    public TransitionKind pendingTransitionKind(UUID companion) {
        PendingTransition transition = pendingTransitions.get(companion);
        return transition == null ? null : transition.kind();
    }

    // ---- 周期、计分与候选 ----

    private static void resetCycleFields(CourseState s) {
        s.themeScore = 0;
        s.effectiveThreshold = 0;
        s.failedMilestones = new ArrayList<>();
        s.stagnantRuns = 0;
        s.scoredMilestones = new ArrayList<>();
        s.baselineMilestones = new ArrayList<>();
        s.currentMilestoneId = "";
    }

    private static void clearGoalCounters(CourseState s) {
        s.completedGoalCount = 0;
        s.notMetCheckCount = 0;
        s.currentGoalId = "";
    }

    private Set<String> failedSet(CourseState s) {
        return new LinkedHashSet<>(s.failedMilestones);
    }

    private void addUnique(List<String> list, String value) {
        if (value != null && !value.isBlank() && !list.contains(value)) {
            list.add(value);
        }
    }

    private CourseFlow.Gain scanInto(CourseState next, UUID companion) {
        if (next.mode != CourseMode.ACTIVE || next.checker != Checker.ADVANCEMENT || !isAchievementRoot(next.themeId)) {
            return new CourseFlow.Gain(List.of(), 0, 0, false);
        }
        Set<String> accounted = new LinkedHashSet<>(next.scoredMilestones);
        accounted.addAll(next.baselineMilestones);
        CourseFlow.Gain gain = CourseFlow.settle(world.tree(), next.themeId, done(companion), accounted);
        if (gain.gained() > 0) {
            next.themeScore += gain.gained();
            for (String id : gain.newlyScored()) {
                addUnique(next.scoredMilestones, id);
            }
            next.failedMilestones.clear();
            next.stagnantRuns = 0;
        }
        return gain;
    }

    private void rebuildBaselineOnActivate(CourseState next, UUID companion) {
        if (next.checker != Checker.ADVANCEMENT || !isAchievementRoot(next.themeId)) {
            return;
        }
        Predicate<String> done = done(companion);
        for (String id : world.tree().visibleInTheme(next.themeId)) {
            if (done.test(id) && !next.scoredMilestones.contains(id) && !next.baselineMilestones.contains(id)) {
                next.baselineMilestones.add(id);
            }
        }
    }

    private void enterAchievementCycleLocked(CourseState next, UUID companion, String themeId, boolean allowSelection) {
        clearGoalCounters(next);
        resetCycleFields(next);
        next.themeId = themeId;
        next.checker = Checker.ADVANCEMENT;
        next.themeVisitId++;
        pendingSelections.remove(companion);
        pendingTransitions.remove(companion);
        next.curriculumRevision++;
        Predicate<String> done = done(companion);
        for (String id : world.tree().visibleInTheme(themeId)) {
            if (done.test(id)) {
                next.baselineMilestones.add(id);
            }
        }
        int remaining = world.tree().remainingScore(themeId, done);
        next.effectiveThreshold = Math.min(CourseFlow.PRESET_THRESHOLD, remaining);
        if (next.effectiveThreshold <= 0) {
            return;
        }
        List<CourseFlow.Candidate> candidates = CourseFlow.candidates(world.tree(), themeId, "",
                CourseFlow.Reason.INITIAL, Set.of(), done, 0, next.effectiveThreshold);
        if (candidates.size() == 1) {
            next.currentMilestoneId = candidates.get(0).id();
        } else if (candidates.size() > 1 && allowSelection) {
            createSelectionLocked(companion, next, CourseFlow.Reason.INITIAL, "", candidates);
        }
    }

    private CourseMilestoneSelection.Request createSelectionLocked(UUID companion, CourseState next,
                                                                   CourseFlow.Reason reason, String anchorId,
                                                                   List<CourseFlow.Candidate> candidates) {
        String themeName = world.themeName(next.themeId);
        List<CourseMilestoneSelection.Candidate> meta = new ArrayList<>();
        for (CourseFlow.Candidate c : candidates) {
            meta.add(new CourseMilestoneSelection.Candidate(c.id(), world.advancementName(c.id()),
                    world.advancementDescription(c.id()), c.score(), c.level(), c.relation()));
        }
        String selectionId = "sel-" + UUID.randomUUID();
        CourseMilestoneSelection.Request request = new CourseMilestoneSelection.Request(selectionId, reason.name(),
                anchorId, next.themeId, themeName, next.themeVisitId, next.curriculumRevision, next.themeScore,
                next.effectiveThreshold, world.tree().remainingScore(next.themeId, done(companion)), next.stagnantRuns,
                List.copyOf(next.failedMilestones), meta);
        pendingSelections.put(companion, new Selection(request));
        next.currentMilestoneId = "";
        return request;
    }

    private void chooseNextLocked(CourseState next, UUID companion, String targetId) {
        next.failedMilestones.clear();
        next.stagnantRuns = 0;
        if (next.effectiveThreshold > 0 && next.themeScore >= next.effectiveThreshold) {
            applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
            return;
        }
        Predicate<String> done = done(companion);
        if (world.tree().remainingScore(next.themeId, done) == 0) {
            applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
            return;
        }
        List<CourseFlow.Candidate> candidates = CourseFlow.candidates(world.tree(), next.themeId, targetId,
                CourseFlow.Reason.TARGET_DONE, Set.of(), done, next.themeScore, next.effectiveThreshold);
        if (candidates.isEmpty()) {
            applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
            return;
        }
        pendingSelections.remove(companion);
        next.curriculumRevision++;
        if (candidates.size() == 1) {
            next.currentMilestoneId = candidates.get(0).id();
        } else {
            createSelectionLocked(companion, next, CourseFlow.Reason.TARGET_DONE, targetId, candidates);
        }
    }

    private void applySwitchThemeLocked(CourseState next, UUID companion, Set<String> visited) {
        if (next.themeId != null && !next.themeId.isBlank()) {
            visited.add(next.themeId);
        }
        Predicate<String> done = done(companion);
        Predicate<CourseTheme> qualified = t -> !visited.contains(t.id)
                && (isAchievementRoot(t.id)
                ? t.allows(Checker.ADVANCEMENT) && world.tree().remainingScore(t.id, done) > 0
                : t.allows(Checker.GOAL_STEWARD));
        String picked = CourseFlow.pickNextTheme(world.themes(), next.themeId, qualified);
        if (picked.isBlank()) {
            pauseNoThemeLocked(next, companion, "no other qualified course theme is available");
            return;
        }
        pendingSelections.remove(companion);
        pendingTransitions.remove(companion);
        if (isAchievementRoot(picked)) {
            enterAchievementCycleLocked(next, companion, picked, true);
            if (next.effectiveThreshold > 0 && next.currentMilestoneId.isBlank()
                    && !pendingSelections.containsKey(companion)) {
                applySwitchThemeLocked(next, companion, visited);
            }
            return;
        }
        resetCycleFields(next);
        clearGoalCounters(next);
        next.themeId = picked;
        next.checker = Checker.GOAL_STEWARD;
        next.themeVisitId++;
        next.curriculumRevision++;
    }

    private void pauseNoThemeLocked(CourseState next, UUID companion, String reason) {
        next.mode = CourseMode.PAUSED_RECOVERY;
        normalizeAutonomyScope(next, CourseMode.ACTIVE);
        pendingSelections.remove(companion);
        pendingTransitions.remove(companion);
        runTracks.remove(companion);
        sink.autonomyMode(companion, CourseMode.PAUSED_RECOVERY);
        next.curriculumRevision++;
        world.notifyOwner(companion, "Autonomous course paused (PAUSED_RECOVERY): " + reason + ".");
    }

    private static CourseState.LastConfirmedReview reviewOf(String advancementId, long revision, long themeVisitId) {
        CourseState.LastConfirmedReview r = new CourseState.LastConfirmedReview();
        r.advancementId = advancementId == null ? "" : advancementId;
        r.revision = revision;
        r.themeVisitId = themeVisitId;
        return r;
    }

    private void chooseNextAfterTargetLocked(CourseState next, UUID companion, String targetId) {
        next.lastConfirmedReview = reviewOf(targetId, next.curriculumRevision, next.themeVisitId);
        chooseNextLocked(next, companion, targetId);
    }

    private boolean reconcileIdleLocked(CourseState next, UUID companion) {
        if (runTracks.containsKey(companion)) {
            // 当前有进行中的主循环 run：任何目标/主题转换都必须等到 run 正常结束后再应用（Q4）。
            return false;
        }
        pendingTransitions.remove(companion);
        Optional<CourseTheme> theme = world.themes().stream().filter(t -> t.id.equals(next.themeId)).findFirst();
        if (theme.isEmpty()) {
            return false;
        }
        if (next.checker != Checker.ADVANCEMENT || !isAchievementRoot(next.themeId)) {
            return false;
        }
        boolean changed = false;
        if (next.themeVisitId <= 0) {
            enterAchievementCycleLocked(next, companion, next.themeId, true);
            changed = true;
        }
        if (next.mode != CourseMode.ACTIVE || next.checker != Checker.ADVANCEMENT || !isAchievementRoot(next.themeId)) {
            return changed;
        }
        if (next.effectiveThreshold <= 0) {
            applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
            return true;
        }
        Predicate<String> done = done(companion);
        if (next.currentMilestoneId.isBlank()) {
            if (pendingSelections.containsKey(companion)) {
                return changed;
            }
            List<CourseFlow.Candidate> candidates = CourseFlow.candidates(world.tree(), next.themeId, "",
                    CourseFlow.Reason.INITIAL, Set.of(), done, next.themeScore, next.effectiveThreshold);
            if (candidates.isEmpty()) {
                applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                return true;
            }
            next.curriculumRevision++;
            if (candidates.size() == 1) {
                next.currentMilestoneId = candidates.get(0).id();
            } else {
                createSelectionLocked(companion, next, CourseFlow.Reason.INITIAL, "", candidates);
            }
            return true;
        }
        boolean targetDone = world.advancementDone(companion, next.currentMilestoneId);
        int remaining = world.tree().remainingScore(next.themeId, done);
        if (next.themeScore >= next.effectiveThreshold || remaining == 0) {
            next.failedMilestones.clear();
            next.stagnantRuns = 0;
            if (targetDone) {
                next.lastConfirmedReview = reviewOf(next.currentMilestoneId, next.curriculumRevision, next.themeVisitId);
            }
            applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
            return true;
        }
        if (targetDone) {
            chooseNextAfterTargetLocked(next, companion, next.currentMilestoneId);
            return true;
        }
        return changed;
    }

    private boolean ensureCourseReadyLocked(CourseState next, UUID companion, boolean allowSelection) {
        boolean changed = false;
        if (next.themeId.isBlank()) {
            String picked = defaultTheme(companion);
            if (picked.isBlank()) {
                if (next.mode == CourseMode.ACTIVE) {
                    pauseNoThemeLocked(next, companion, "no course theme is available");
                    return true;
                }
                return false;
            }
            Optional<CourseTheme> found = world.themes().stream().filter(t -> t.id.equals(picked)).findFirst();
            if (found.isEmpty()) {
                return false;
            }
            if (isAchievementRoot(picked) && found.get().allows(Checker.ADVANCEMENT)) {
                enterAchievementCycleLocked(next, companion, picked, allowSelection);
            } else {
                clearGoalCounters(next);
                resetCycleFields(next);
                next.themeId = picked;
                next.checker = found.get().allows(Checker.GOAL_STEWARD) ? Checker.GOAL_STEWARD : Checker.ADVANCEMENT;
                next.themeVisitId++;
                next.curriculumRevision++;
            }
            return true;
        }
        Optional<CourseTheme> found = world.themes().stream().filter(t -> t.id.equals(next.themeId)).findFirst();
        if (found.isEmpty()) {
            return false;
        }
        CourseTheme theme = found.get();
        if (next.checker == null || !theme.allows(next.checker)) {
            next.checker = theme.allows(Checker.ADVANCEMENT) && isAchievementRoot(next.themeId)
                    ? Checker.ADVANCEMENT : Checker.GOAL_STEWARD;
            changed = true;
        }
        if (next.checker == Checker.ADVANCEMENT && !isAchievementRoot(next.themeId)) {
            if (theme.allows(Checker.GOAL_STEWARD)) {
                next.checker = Checker.GOAL_STEWARD;
                changed = true;
            } else {
                return changed;
            }
        }
        if (next.checker == Checker.GOAL_STEWARD) {
            if (!next.currentMilestoneId.isBlank()) {
                next.currentMilestoneId = "";
                changed = true;
            }
            if (next.themeScore != 0 || next.effectiveThreshold != 0 || next.stagnantRuns != 0
                    || !next.failedMilestones.isEmpty() || !next.scoredMilestones.isEmpty()
                    || !next.baselineMilestones.isEmpty()) {
                resetCycleFields(next);
                changed = true;
            }
            return changed;
        }
        if (next.themeVisitId <= 0) {
            enterAchievementCycleLocked(next, companion, next.themeId, allowSelection);
            return true;
        }
        if (next.effectiveThreshold <= 0) {
            return changed;
        }
        if (next.currentMilestoneId.isBlank() && !pendingSelections.containsKey(companion)) {
            List<CourseFlow.Candidate> candidates = CourseFlow.candidates(world.tree(), next.themeId, "",
                    CourseFlow.Reason.INITIAL, Set.of(), done(companion), next.themeScore, next.effectiveThreshold);
            if (candidates.size() == 1) {
                next.currentMilestoneId = candidates.get(0).id();
                next.curriculumRevision++;
                changed = true;
            } else if (candidates.size() > 1 && allowSelection) {
                next.curriculumRevision++;
                createSelectionLocked(companion, next, CourseFlow.Reason.INITIAL, "", candidates);
                changed = true;
            }
        }
        return changed;
    }

    private void clearRuntimeForCompanion(UUID companion) {
        pendingTransitions.remove(companion);
        pendingSelections.remove(companion);
        runTracks.remove(companion);
    }

    public void clearRuntime(UUID companion) {
        clearRuntimeForCompanion(companion);
    }

    /** 非 ACTIVE 状态不该带 token；删除当前主题等管理动作强制收口。 */
    public void closeStaleAutonomyScope(UUID companion) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            if (state.mode != CourseMode.ACTIVE && !state.autonomySession.isBlank()) {
                CourseState next = copy(state);
                next.autonomySession = "";
                commit(companion, next, true);
            }
        }
    }

    private void ensureMilestoneLocked(CourseState next, UUID companion, boolean allowSelection) {
        ensureCourseReadyLocked(next, companion, allowSelection);
        if (next.mode == CourseMode.ACTIVE) {
            reconcileIdleLocked(next, companion);
        }
    }

    public void ensureMilestone(UUID companion) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            CourseState next = copy(state);
            boolean changed = ensureCourseReadyLocked(next, companion, false);
            if (next.mode == CourseMode.ACTIVE) {
                changed |= reconcileIdleLocked(next, companion);
            }
            if (changed) {
                commit(companion, next, false);
            }
        }
    }

    // ---- 审核 ----

    public Outcome review(UUID companion, String advancementId, long revision) {
        synchronized (stateLock) {
            CourseState snapshot = state(companion);
            boolean exists = world.advancementExists(advancementId);
            boolean done = exists && world.advancementDone(companion, advancementId);
            CourseRules.Decision decision = CourseRules.precheck(snapshot, advancementId, revision, exists, done);
            PendingTransition alreadyLocked = pendingTransitions.get(companion);
            if (alreadyLocked != null && alreadyLocked.source() == TransitionSource.MAIN
                    && alreadyLocked.revision() == snapshot.curriculumRevision
                    && alreadyLocked.themeVisitId() == snapshot.themeVisitId
                    && revision == snapshot.curriculumRevision
                    && alreadyLocked.targetId().equals(advancementId)
                    && snapshot.currentMilestoneId.equals(advancementId) && done) {
                // 主路径已确认并在等待当前 run 正常结束：重复申报幂等，不重复计分/锁定/换题。
                return outcome(ReviewResult.ALREADY_CONFIRMED,
                        "This milestone is already confirmed and the course is waiting for this run to end.",
                        snapshot, true);
            }
            CourseState next = copy(snapshot);
            CourseFlow.Gain gain = null;
            if (next.mode == CourseMode.ACTIVE && next.checker == Checker.ADVANCEMENT && isAchievementRoot(next.themeId)) {
                gain = scanInto(next, companion);
            }
            if (decision.result() != null) {
                if (gain != null && gain.gained() > 0) {
                    commit(companion, next, true);
                }
                return outcome(decision.result(), decision.message(), state(companion), false);
            }
            if (snapshot.mode != CourseMode.ACTIVE) {
                // 非 ACTIVE 期间完成的成就不得通过自述确认补分，也不能在暂停态应用确认。
                return outcome(ReviewResult.STALE,
                        "The course is not active; a confirmation cannot be applied while paused or stopped.",
                        snapshot, false);
            }
            next.lastConfirmedReview = reviewOf(advancementId, snapshot.curriculumRevision, next.themeVisitId);
            next.failedMilestones.clear();
            next.stagnantRuns = 0;
            next.curriculumRevision = snapshot.curriculumRevision + 1;
            Predicate<String> donePred = done(companion);
            int remaining = world.tree().remainingScore(next.themeId, donePred);
            List<CourseFlow.Candidate> candidates = CourseFlow.candidates(world.tree(), next.themeId, advancementId,
                    CourseFlow.Reason.TARGET_DONE, Set.of(), donePred, next.themeScore, next.effectiveThreshold);
            boolean switchTheme = next.themeScore >= next.effectiveThreshold || remaining == 0 || candidates.isEmpty();
            pendingTransitions.put(companion, new PendingTransition(
                    switchTheme ? TransitionKind.SWITCH_THEME : TransitionKind.SELECT_NEXT_MILESTONE,
                    advancementId, next.themeVisitId, next.curriculumRevision, TransitionSource.MAIN));
            String message = switchTheme
                    ? "Milestone confirmed. The course is closing and will switch to the next qualified theme after this run ends."
                    : "Milestone confirmed. The course is closing and will choose the next milestone after this run ends.";
            if (!commit(companion, next, true)) {
                pendingTransitions.remove(companion);
                return outcome(ReviewResult.ERROR,
                        "The course state could not be saved; the old state is kept and progress is paused.",
                        state(companion), false);
            }
            return outcome(ReviewResult.CONFIRMED, message, next, true);
        }
    }

    private Outcome outcome(ReviewResult result, String message, CourseState state, boolean completed) {
        return new Outcome(result, message, state.currentMilestoneId, state.curriculumRevision,
                completed || (!state.currentMilestoneId.isBlank()
                        && world.advancementDone(state.companion(), state.currentMilestoneId)),
                state);
    }

    private boolean commit(UUID companion, CourseState next, boolean push) {
        next.schemaVersion = CourseState.SCHEMA_VERSION;
        if (!sink.save(next)) {
            return false;
        }
        states.put(companion, next);
        sink.autonomyMode(companion, next.mode);
        if (push) {
            sink.publish(next);
        }
        return true;
    }

    // ---- 完整 run 事件与选题提交 ----

    public RunDecision runEvent(UUID companion, String kind, long visitId, long revision) {
        synchronized (stateLock) {
            String k = kind == null ? "" : kind.toUpperCase(Locale.ROOT);
            CourseState state = state(companion);
            if ("STARTED".equals(k)) {
                if (state.mode == CourseMode.ACTIVE && state.checker == Checker.ADVANCEMENT
                        && isAchievementRoot(state.themeId) && !state.currentMilestoneId.isBlank()
                        && (visitId == 0 || visitId == state.themeVisitId)) {
                    runTracks.put(companion, new RunTrack(state.themeVisitId, state.themeScore));
                }
                return null;
            }
            if ("FAILED".equals(k) || "HALTED".equals(k) || "RESEARCH_FAILED".equals(k)) {
                runTracks.remove(companion);
                pendingTransitions.remove(companion);
                return null;
            }
            if (!"DONE".equals(k)) {
                return null;
            }
            RunTrack track = runTracks.remove(companion);
            if (state.mode != CourseMode.ACTIVE || state.checker != Checker.ADVANCEMENT
                    || !isAchievementRoot(state.themeId)) {
                return new RunDecision("IGNORED", "not an active fixed-achievement course");
            }
            if (visitId != 0 && visitId != state.themeVisitId) {
                return new RunDecision("IGNORED", "stale course theme visit");
            }
            if (track != null && track.visitId != state.themeVisitId) {
                return new RunDecision("IGNORED", "stale course theme visit");
            }
            if (state.currentMilestoneId.isBlank()) {
                // 没有已选定目标的“run”（例如纯选题/初始化阶段）不计入停滞、不触发兜底转换。
                return new RunDecision("IGNORED", "no current milestone is selected");
            }
            CourseState next = copy(state);
            int scoreBeforeScan = next.themeScore;
            int startScore = track != null ? track.startScore : scoreBeforeScan;
            CourseFlow.Gain gain = scanInto(next, companion);
            boolean hadPoints = next.themeScore > startScore || (track == null && gain.gained() > 0);
            String target = next.currentMilestoneId;
            Predicate<String> done = done(companion);
            boolean targetDone = !target.isBlank() && world.advancementDone(companion, target);
            int remaining = world.tree().remainingScore(next.themeId, done);
            boolean thresholdReached = next.effectiveThreshold > 0 && next.themeScore >= next.effectiveThreshold;
            boolean allDone = remaining == 0;
            List<CourseFlow.Candidate> after = targetDone
                    ? CourseFlow.candidates(world.tree(), next.themeId, target, CourseFlow.Reason.TARGET_DONE, Set.of(),
                    done, next.themeScore, next.effectiveThreshold)
                    : List.of();
            boolean needsSwitch = thresholdReached || allDone || (targetDone && after.isEmpty());
            boolean needsNext = targetDone && !needsSwitch;
            boolean transitioned = false;
            PendingTransition pending = pendingTransitions.get(companion);
            boolean pendingValid = pending != null && pending.themeVisitId() == next.themeVisitId
                    && pending.revision() == next.curriculumRevision;
            if (pendingValid) {
                if (pending.source() == TransitionSource.FALLBACK && (needsSwitch || needsNext)) {
                    // 兜底记录的类型可能已经被同一 run 后续的权威分数/候选变化淘汰：按最终权威状态重新确认。
                    pendingTransitions.remove(companion);
                    if (targetDone) {
                        next.lastConfirmedReview = reviewOf(target, next.curriculumRevision, next.themeVisitId);
                        next.failedMilestones.clear();
                        next.stagnantRuns = 0;
                    }
                    if (needsSwitch) {
                        applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                    } else {
                        chooseNextLocked(next, companion, target);
                    }
                } else {
                    if (pending.source() == TransitionSource.FALLBACK && targetDone) {
                        next.lastConfirmedReview = reviewOf(target, next.curriculumRevision, next.themeVisitId);
                        next.failedMilestones.clear();
                        next.stagnantRuns = 0;
                    }
                    applyPendingTransitionLocked(next, companion);
                }
                transitioned = true;
            } else if (needsSwitch || needsNext) {
                pendingTransitions.remove(companion);
                if (targetDone) {
                    next.lastConfirmedReview = reviewOf(target, next.curriculumRevision, next.themeVisitId);
                    next.failedMilestones.clear();
                    next.stagnantRuns = 0;
                }
                if (needsSwitch) {
                    applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                } else {
                    chooseNextLocked(next, companion, target);
                }
                transitioned = true;
            } else if (next.effectiveThreshold <= 0) {
                pendingTransitions.remove(companion);
                applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                transitioned = true;
            } else if (!hadPoints) {
                pendingTransitions.remove(companion);
                next.stagnantRuns++;
                if (next.stagnantRuns >= CourseFlow.STAGNANT_RUNS_TO_FAIL) {
                    next.stagnantRuns = 0;
                    if (!target.isBlank()) {
                        addUnique(next.failedMilestones, target);
                    }
                    if (CourseFlow.failedCount(next.failedMilestones) >= CourseFlow.MAX_FAILED_MILESTONES) {
                        applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                        transitioned = true;
                    } else {
                        List<CourseFlow.Candidate> candidates = CourseFlow.candidates(world.tree(), next.themeId, "",
                                CourseFlow.Reason.STAGNATION, failedSet(next), done, next.themeScore,
                                next.effectiveThreshold);
                        if (candidates.isEmpty()) {
                            applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                            transitioned = true;
                        } else if (candidates.size() == 1) {
                            pendingSelections.remove(companion);
                            next.curriculumRevision++;
                            next.currentMilestoneId = candidates.get(0).id();
                            transitioned = true;
                        } else {
                            next.curriculumRevision++;
                            createSelectionLocked(companion, next, CourseFlow.Reason.STAGNATION, target, candidates);
                            transitioned = true;
                        }
                    }
                }
            } else {
                pendingTransitions.remove(companion);
            }
            if (!commit(companion, next, true)) {
                clearRuntimeForCompanion(companion);
                return new RunDecision("PAUSED",
                        "The course state could not be saved; the old state is kept and progress is paused.");
            }
            if (next.mode == CourseMode.PAUSED_RECOVERY) {
                return new RunDecision("PAUSED",
                        "The course has no qualified next theme; autonomous mode is PAUSED_RECOVERY.");
            }
            if (pendingSelections.containsKey(companion)) {
                return new RunDecision("SELECTING", "Waiting for the isolated milestone selection call.");
            }
            if (transitioned) {
                return new RunDecision("TRANSITIONED", "The course transitioned to its next milestone/theme.");
            }
            return new RunDecision("CONTINUE", "Continue the current course unit.");
        }
    }

    private void applyPendingTransitionLocked(CourseState next, UUID companion) {
        PendingTransition p = pendingTransitions.remove(companion);
        if (p == null) {
            return;
        }
        if (p.themeVisitId() != next.themeVisitId || p.revision() != next.curriculumRevision) {
            return;
        }
        if (p.kind() == TransitionKind.SWITCH_THEME) {
            applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
        } else {
            chooseNextLocked(next, companion, p.targetId());
        }
    }

    public SelectDecision selectMilestone(UUID companion, String selectionId, String advancementId, long revision) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            Selection selection = pendingSelections.get(companion);
            if (selection == null || !selection.request().selectionId().equals(selectionId)
                    || state.mode != CourseMode.ACTIVE || state.checker != Checker.ADVANCEMENT
                    || selection.request().themeVisitId() != state.themeVisitId
                    || selection.request().revision() != state.curriculumRevision
                    || revision != state.curriculumRevision) {
                return new SelectDecision("STALE", "The milestone selection is no longer pending.");
            }
            CourseMilestoneSelection.Request request = selection.request();
            if (request.candidate(advancementId) == null) {
                return new SelectDecision("INVALID", "The choice is not one of the frozen candidate milestones.");
            }
            CourseFlow.Reason reason = reasonOf(request.reason());
            List<CourseFlow.Candidate> current = CourseFlow.candidates(world.tree(), state.themeId,
                    request.anchorId(), reason, failedSet(state), done(companion), state.themeScore,
                    state.effectiveThreshold);
            if (CourseFlow.find(current, advancementId) == null) {
                return new SelectDecision("INVALID", "The chosen milestone is no longer qualified.");
            }
            CourseState next = copy(state);
            pendingSelections.remove(companion);
            next.currentMilestoneId = advancementId;
            next.curriculumRevision++;
            if (!commit(companion, next, true)) {
                pendingSelections.put(companion, selection);
                return new SelectDecision("ERROR", "The course state could not be saved.");
            }
            return new SelectDecision("OK", "Milestone selected: " + advancementId);
        }
    }

    private static CourseFlow.Reason reasonOf(String name) {
        try {
            return CourseFlow.Reason.valueOf(name);
        } catch (RuntimeException e) {
            return CourseFlow.Reason.INITIAL;
        }
    }

    // ---- 模式、主题与作用域 ----

    public static void normalizeAutonomyScope(CourseState next, CourseMode previousMode) {
        if (next.mode != CourseMode.ACTIVE) {
            next.autonomySession = "";
        } else if (previousMode != CourseMode.ACTIVE
                || next.autonomySession == null || next.autonomySession.isBlank()) {
            next.autonomySession = UUID.randomUUID().toString();
        }
    }

    public boolean acceptsAutonomyScope(UUID companion, String session) {
        if (session == null || session.isBlank()) {
            return true;
        }
        CourseState state = state(companion);
        return state.mode == CourseMode.ACTIVE && session.equals(state.autonomySession);
    }

    public String autonomySession(UUID companion) {
        CourseState state = state(companion);
        return state.mode == CourseMode.ACTIVE ? state.autonomySession : "";
    }

    public void rotateAutonomySession(UUID companion, String reason) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            if (state.mode != CourseMode.ACTIVE) {
                return;
            }
            clearRuntimeForCompanion(companion);
            CourseState next = copy(state);
            next.autonomySession = UUID.randomUUID().toString();
            commit(companion, next, true);
        }
    }

    public CourseState setMode(UUID companion, CourseMode mode) {
        return changeMode(companion, mode, false);
    }

    public CourseState setModeAndCommit(UUID companion, CourseMode mode) {
        return changeMode(companion, mode, true);
    }

    private CourseState changeMode(UUID companion, CourseMode mode, boolean push) {
        synchronized (stateLock) {
            CourseState state = state(companion);
            CourseState next = copy(state);
            if (state.mode == CourseMode.ACTIVE && mode != CourseMode.ACTIVE) {
                scanInto(next, companion);
                clearRuntimeForCompanion(companion);
            }
            next.mode = mode;
            boolean enteringActive = mode == CourseMode.ACTIVE && state.mode != CourseMode.ACTIVE;
            if (enteringActive) {
                normalizeAutonomyScope(next, state.mode);
                rebuildBaselineOnActivate(next, companion);
                ensureCourseReadyLocked(next, companion, true);
                if (next.mode == CourseMode.ACTIVE) {
                    reconcileIdleLocked(next, companion);
                }
                if (next.mode != CourseMode.ACTIVE) {
                    normalizeAutonomyScope(next, CourseMode.ACTIVE);
                }
            } else {
                if (mode == CourseMode.ACTIVE) {
                    ensureMilestoneLocked(next, companion, true);
                }
                normalizeAutonomyScope(next, state.mode);
            }
            if (!commit(companion, next, push)) {
                clearRuntimeForCompanion(companion);
                return state(companion);
            }
            return next;
        }
    }

    public CourseState chooseTheme(UUID companion, String themeId, Checker checker, boolean autonomousActive) {
        if (autonomousActive) {
            throw new IllegalStateException("autonomous mode is active; exit it before changing themes");
        }
        Optional<CourseTheme> theme = world.themes().stream().filter(t -> t.id.equals(themeId)).findFirst();
        if (theme.isEmpty()) {
            throw new IllegalArgumentException("unknown theme " + themeId);
        }
        if (checker != null && !theme.get().allows(checker)) {
            throw new IllegalArgumentException("theme " + themeId + " does not allow checker " + checker);
        }
        synchronized (stateLock) {
            CourseState state = state(companion);
            CourseState next = copy(state);
            clearRuntimeForCompanion(companion);
            Checker resolved = checker;
            if (resolved == null) {
                resolved = theme.get().allows(next.checker) ? next.checker
                        : (isAchievementRoot(themeId) && theme.get().allows(Checker.ADVANCEMENT)
                        ? Checker.ADVANCEMENT : Checker.GOAL_STEWARD);
            }
            if (resolved == Checker.ADVANCEMENT && isAchievementRoot(themeId)) {
                enterAchievementCycleLocked(next, companion, themeId, false);
            } else {
                resetCycleFields(next);
                next.themeId = themeId;
                next.checker = resolved;
                next.themeVisitId++;
                next.curriculumRevision++;
            }
            normalizeAutonomyScope(next, state.mode);
            if (!commit(companion, next, true)) {
                clearRuntimeForCompanion(companion);
                return state(companion);
            }
            return next;
        }
    }

    public void onClientPresenceChanged(UUID companion, boolean present) {
        if (!present) {
            if (state(companion).mode == CourseMode.ACTIVE) {
                changeMode(companion, CourseMode.PAUSED_RECOVERY, false);
            }
            return;
        }
        sink.publish(state(companion));
    }

    // ---- 开放主题 GoalSteward 计数 ----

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
                if (!commit(companion, next, true)) {
                    clearRuntimeForCompanion(companion);
                }
                return state(companion);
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
                clearRuntimeForCompanion(companion);
                sink.autonomyMode(companion, CourseMode.PAUSED_RECOVERY);
                commit(companion, next, true);
                return state(companion);
            }
            next.lastAppliedVerdictRevision = sequence;
            if ("MET".equals(k)) {
                next.completedGoalCount++;
                if (next.completedGoalCount >= CourseServer.GOAL_MET_TO_SWITCH) {
                    applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                } else {
                    next.curriculumRevision++;
                    next.currentGoalId = "";
                }
            } else {
                next.notMetCheckCount++;
                if (next.notMetCheckCount >= CourseServer.NOT_MET_TO_SWITCH) {
                    applySwitchThemeLocked(next, companion, new LinkedHashSet<>());
                }
            }
            normalizeAutonomyScope(next, state.mode);
            if (!commit(companion, next, true)) {
                clearRuntimeForCompanion(companion);
                return state(companion);
            }
            return next;
        }
    }

    // ---- 周期检查（每 100 次 tick 一次）与提示词片段 ----

    public void tick() {
        if (++tickCounter % 100 != 0) {
            return;
        }
        synchronized (stateLock) {
            for (UUID companion : new ArrayList<>(states.keySet())) {
                CourseState state = state(companion);
                if (state.mode != CourseMode.ACTIVE || state.checker != Checker.ADVANCEMENT
                        || !isAchievementRoot(state.themeId)) {
                    continue;
                }
                CourseState next = copy(state);
                boolean changed = false;
                CourseFlow.Gain gain = scanInto(next, companion);
                if (gain.gained() > 0) {
                    changed = true;
                }
                if (next.themeVisitId <= 0) {
                    changed |= ensureCourseReadyLocked(next, companion, true);
                }
                boolean idle = !runTracks.containsKey(companion);
                if (idle) {
                    changed |= reconcileIdleLocked(next, companion);
                } else {
                    boolean targetDone = !next.currentMilestoneId.isBlank()
                            && world.advancementDone(companion, next.currentMilestoneId);
                    int remaining = world.tree().remainingScore(next.themeId, done(companion));
                    boolean thresholdReached = next.effectiveThreshold > 0
                            && next.themeScore >= next.effectiveThreshold;
                    boolean allDone = remaining == 0;
                    if ((targetDone || thresholdReached || allDone)) {
                        PendingTransition existing = pendingTransitions.get(companion);
                        if (existing == null) {
                            TransitionKind kind = TransitionKind.SELECT_NEXT_MILESTONE;
                            if (thresholdReached || allDone) {
                                kind = TransitionKind.SWITCH_THEME;
                            } else if (targetDone) {
                                List<CourseFlow.Candidate> after = CourseFlow.candidates(world.tree(), next.themeId,
                                        next.currentMilestoneId, CourseFlow.Reason.TARGET_DONE, Set.of(),
                                        done(companion), next.themeScore, next.effectiveThreshold);
                                if (after.isEmpty()) {
                                    kind = TransitionKind.SWITCH_THEME;
                                }
                            }
                            pendingTransitions.put(companion, new PendingTransition(kind, next.currentMilestoneId,
                                    next.themeVisitId, next.curriculumRevision, TransitionSource.FALLBACK));
                            changed = true;
                        }
                    }
                }
                if (changed) {
                    commit(companion, next, true);
                }
            }
        }
    }

    public String courseXml(UUID companion) {
        CourseState state = state(companion);
        if (state.themeId.isBlank()) {
            return "";
        }
        boolean goalTheme = state.checker == Checker.GOAL_STEWARD;
        if (!goalTheme && state.currentMilestoneId.isBlank()
                && !pendingSelections.containsKey(companion) && state.effectiveThreshold <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<course>\n");
        sb.append("  <theme>").append(escapeXml(state.themeId)).append("</theme>\n");
        if (!goalTheme) {
            sb.append("  <score>").append(state.themeScore).append("</score>\n");
            sb.append("  <threshold>").append(state.effectiveThreshold).append("</threshold>\n");
            if (!state.failedMilestones.isEmpty()) {
                sb.append("  <failed_milestones>").append(escapeXml(String.join(", ", state.failedMilestones)))
                        .append("</failed_milestones>\n");
            }
            sb.append("  <stagnant_runs>").append(state.stagnantRuns).append("</stagnant_runs>\n");
            if (pendingSelections.containsKey(companion)) {
                sb.append("  <selection_pending>true</selection_pending>\n");
            }
        }
        if (!state.currentMilestoneId.isBlank()) {
            boolean done = world.advancementDone(companion, state.currentMilestoneId);
            sb.append("  <advancement>").append(escapeXml(state.currentMilestoneId)).append("</advancement>\n");
            sb.append("  <completed>").append(done).append("</completed>\n");
        }
        sb.append("</course>");
        return sb.toString();
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
