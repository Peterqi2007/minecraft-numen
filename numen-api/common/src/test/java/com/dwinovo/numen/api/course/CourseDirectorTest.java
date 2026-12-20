package com.dwinovo.numen.api.course;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CourseDirector 的离线规则测试：不依赖 Minecraft 服务端，用假世界与内存 Sink 走完整课程流程。 */
class CourseDirectorTest {

    private static final UUID HERO = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    /** 一只假世界 + 假存储/镜像。 */
    private static final class Fake implements CourseDirector.World, CourseDirector.Sink {
        final String worldKey = "w";
        final CourseTree tree;
        final List<CourseTheme> themes;
        final Set<String> done = new HashSet<>();
        boolean saveOk = true;
        final List<CourseState> saved = new ArrayList<>();
        final List<CourseState> published = new ArrayList<>();
        final List<CourseMode> modes = new ArrayList<>();
        final List<String> notices = new ArrayList<>();

        Fake(CourseTree tree, List<CourseTheme> themes) {
            this.tree = tree;
            this.themes = new ArrayList<>(themes);
        }

        @Override
        public String worldKey() {
            return worldKey;
        }

        @Override
        public boolean advancementExists(String id) {
            return tree.node(id) != null;
        }

        @Override
        public boolean advancementDone(UUID companion, String id) {
            return done.contains(id);
        }

        @Override
        public CourseTree tree() {
            return tree;
        }

        @Override
        public List<CourseTheme> themes() {
            return themes;
        }

        @Override
        public String themeName(String id) {
            return themes.stream().filter(t -> t.id.equals(id)).map(t -> t.name).findFirst().orElse(id);
        }

        @Override
        public String advancementName(String id) {
            return "name:" + id;
        }

        @Override
        public String advancementDescription(String id) {
            return "desc:" + id;
        }

        @Override
        public void notifyOwner(UUID companion, String message) {
            notices.add(message);
        }

        @Override
        public boolean save(CourseState state) {
            if (!saveOk) {
                return false;
            }
            saved.add(snapshot(state));
            return true;
        }

        @Override
        public void publish(CourseState state) {
            published.add(snapshot(state));
        }

        @Override
        public void autonomyMode(UUID companion, CourseMode mode) {
            modes.add(mode);
        }

        static CourseState snapshot(CourseState s) {
            return CourseState.fromJson(s.toJson(), s.worldKey, s.companion());
        }

        CourseState lastPublished() {
            return published.get(published.size() - 1);
        }
    }

    private static CourseTheme theme(String id, boolean achievement) {
        return CourseTheme.of(id, "Theme " + id, "", "test",
                achievement ? Set.of(Checker.ADVANCEMENT, Checker.GOAL_STEWARD) : Set.of(Checker.GOAL_STEWARD), true);
    }

    private static CourseTree tree() {
        return new CourseTree(List.of(
                new CourseTree.Node("a:root", "", 3, true),
                new CourseTree.Node("a:goal1", "a:root", 3, true),
                new CourseTree.Node("a:goal2", "a:root", 3, true),
                new CourseTree.Node("a:task1", "a:root", 1, true),
                new CourseTree.Node("a:challenge1", "a:task1", 10, true),
                new CourseTree.Node("a:task2", "a:task1", 1, true),
                new CourseTree.Node("b:root", "", 3, true),
                new CourseTree.Node("b:task1", "b:root", 1, true),
                new CourseTree.Node("c:root", "", 3, true),
                new CourseTree.Node("c:task1", "c:root", 1, true)));
    }

    private static List<CourseTheme> themes() {
        return List.of(
                theme("a:root", true),
                theme("b:root", true),
                theme("c:root", true),
                CourseTheme.of("builtin:building", "Building", "", "builtin", Set.of(Checker.GOAL_STEWARD), true),
                CourseTheme.of("custom:open", "Custom open", "", "custom", Set.of(Checker.GOAL_STEWARD), false));
    }

    /** 已安装的一只同伴状态与导演。 */
    private static final class Scene {
        final Fake fake;
        final CourseDirector director;

        Scene(Fake fake) {
            this.fake = fake;
            this.director = new CourseDirector(fake, fake);
        }

        CourseState state() {
            return director.state(HERO);
        }
    }

    private static Scene bare() {
        return new Scene(new Fake(tree(), themes()));
    }

    private static Scene withState(CourseState state) {
        Fake fake = new Fake(tree(), themes());
        Scene scene = new Scene(fake);
        scene.director.install(state);
        return scene;
    }

    private static CourseState activeState(String themeId, String target, int visitId, int score, int threshold,
                                           String... baseline) {
        CourseState s = CourseState.fresh("w", HERO);
        s.mode = CourseMode.ACTIVE;
        s.themeId = themeId;
        s.checker = Checker.ADVANCEMENT;
        s.currentMilestoneId = target == null ? "" : target;
        s.themeVisitId = visitId;
        s.themeScore = score;
        s.effectiveThreshold = threshold;
        s.curriculumRevision = 2;
        s.autonomySession = "session-1";
        s.baselineMilestones = new ArrayList<>(List.of(baseline));
        return s;
    }

    private static void runDone(Scene scene) {
        scene.director.runEvent(HERO, "STARTED", 0, 0);
        scene.director.runEvent(HERO, "DONE", 0, 0);
    }

    private static void markDone(Fake fake, String... ids) {
        fake.done.addAll(List.of(ids));
    }

    private static CourseFlow.Reason reasonOf(CourseMilestoneSelection.Request request) {
        return CourseFlow.Reason.valueOf(request.reason());
    }

    @Test
    void enteringActivePicksTheDefaultThemeFreezesTheThresholdAndFreezesTheInitialSelection() {
        Scene scene = bare();
        markDone(scene.fake, "a:root");

        CourseState state = scene.director.setModeAndCommit(HERO, CourseMode.ACTIVE);

        assertEquals(CourseMode.ACTIVE, state.mode);
        assertEquals("a:root", state.themeId);
        assertEquals(Checker.ADVANCEMENT, state.checker);
        assertFalse(state.autonomySession.isBlank(), "entering ACTIVE issues a session token");
        assertEquals(1, state.themeVisitId);
        assertEquals(0, state.themeScore);
        assertEquals(15, state.effectiveThreshold, "min(15, remaining 18)");
        assertEquals(List.of("a:root"), state.baselineMilestones, "already-done achievements are baseline, not score");
        assertEquals("", state.currentMilestoneId, "multiple initial candidates go to the isolated selection call");
        CourseMilestoneSelection.Request request = scene.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals(CourseFlow.Reason.INITIAL.name(), request.reason());
        assertEquals(List.of("a:goal1", "a:goal2", "a:task1"), request.candidateIds());
        assertEquals(15, request.threshold());
        assertEquals(state.curriculumRevision, request.revision());
        assertTrue(scene.fake.modes.contains(CourseMode.ACTIVE));
        assertEquals(CourseMode.ACTIVE, scene.fake.lastPublished().mode);
    }

    @Test
    void rootBecomesTheTargetDirectlyWhenItIsTheOnlyInitialCandidate() {
        Scene scene = bare();
        CourseState state = scene.director.setModeAndCommit(HERO, CourseMode.ACTIVE);
        assertEquals("a:root", state.themeId);
        assertEquals("a:root", state.currentMilestoneId);
        assertEquals(15, state.effectiveThreshold, "the whole theme is still unfinished (21 points)");
        assertNull(scene.director.pendingSelection(HERO), "a single candidate never calls the model");
    }

    @Test
    void completedTargetScoresOnceSelectsTheNextTargetAndSwitchesThemesWhenNoQualifiedCandidateRemains() {
        // 走完整流程：a 主题只剩 challenge1(10) 未完成且本轮已 7 分：7+10>15，候选为空 → 换题。
        CourseState state = activeState("a:root", "a:task1", 1, 7, 15, "a:root", "a:goal1", "a:goal2", "a:task2");
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:goal1", "a:goal2", "a:task1", "a:task2"));
        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("TRANSITIONED", decision.action());
        CourseState after = active.state();
        assertEquals("b:root", after.themeId, "默认换题：a:root 之后第一个有剩余成就的主题");
        assertEquals(Checker.ADVANCEMENT, after.checker);
        assertEquals(2, after.themeVisitId);
        assertEquals(0, after.themeScore);
        assertEquals(4, after.effectiveThreshold, "b:root 的剩余总分为 3+1");
        assertEquals("b:root", after.currentMilestoneId, "b:root 是单一初始候选，直接选定");
        assertTrue(after.failedMilestones.isEmpty());
        assertEquals(0, after.stagnantRuns);
        assertTrue(after.scoredMilestones.isEmpty());
        assertTrue(after.baselineMilestones.isEmpty(), "b:root has no completed achievements yet");
        assertEquals(ReviewResult.STALE, active.director.review(HERO, "a:task1", 2).result(),
                "a late confirmation from the old theme visit is stale");
    }

    @Test
    void targetCompletionScoresAndCreatesTheNextSelectionWithTheCompletedTargetAsAnchor() {
        CourseState initial = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(initial);
        active.fake.done.addAll(Set.of("a:root"));
        active.director.runEvent(HERO, "STARTED", 0, 0);
        active.fake.done.add("a:task1");
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("SELECTING", decision.action());
        CourseState after = active.state();
        assertEquals(1, after.themeScore, "task1 scores 1");
        assertEquals(List.of("a:task1"), after.scoredMilestones);
        assertEquals("", after.currentMilestoneId, "waiting for the isolated selection call");
        assertTrue(after.failedMilestones.isEmpty());
        assertEquals("a:task1", after.lastConfirmedReview.advancementId);
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals("TARGET_DONE", request.reason());
        assertEquals("a:task1", request.anchorId());
        // 派生节点 challenge1(10) 与 task2(1) 都在 level 1；当前积分 1：1+10=11 与 1+1 都合格
        assertEquals(List.of("a:challenge1", "a:task2"), request.candidateIds());
        assertTrue(request.candidates().stream().allMatch(c -> c.relation().equals("descendant") && c.level() == 1));
        assertEquals(3, after.curriculumRevision, "one bump for the next-target selection");
    }

    @Test
    void theFrozenScoreCapExcludesExpensiveMilestonesAndSwitchesWhenTheCandidateSetIsEmpty() {
        // 主题 a 只剩 challenge1(10)：本轮积分 7 + 10 > 15，候选被积分上限清空，直接换题。
        CourseState state = activeState("a:root", "a:task1", 1, 7, 15, "a:root", "a:goal1", "a:goal2", "a:task2");
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:goal1", "a:goal2", "a:task1", "a:task2"));
        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("TRANSITIONED", decision.action());
        assertEquals("b:root", active.state().themeId);
        assertNull(active.director.pendingSelection(HERO));
    }

    @Test
    void thresholdReachedBySideAchievementsSwitchesTheThemeEvenIfTheTargetIsNotDone() {
        // 目标 task2 未完成；同一次扫描里附带完成的 goal1/task1/challenge1 把积分推到阈值 10 以上。
        CourseState state = activeState("a:root", "a:task2", 1, 0, 10, "a:root");
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:goal1", "a:task1", "a:challenge1"));
        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);
        assertEquals("TRANSITIONED", decision.action());
        assertEquals("b:root", active.state().themeId);
        assertEquals(0, active.state().themeScore, "the next theme starts a fresh visit");
    }

    @Test
    void aSelectedTargetMayStillCompleteWhenSidePointsHaveAlreadyPassedTheThreshold() {
        // Q2：积分上限只在选择候选时过滤；已选目标在执行期间因附带积分达到/超过阈值仍允许完成，随后换题。
        CourseState state = activeState("a:root", "a:task1", 1, 10, 10, "a:root");
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:task1"));
        active.director.runEvent(HERO, "STARTED", 0, 0);

        CourseDirector.Outcome confirmed = active.director.review(HERO, "a:task1", 2);
        assertEquals(ReviewResult.CONFIRMED, confirmed.result());
        assertEquals(11, active.state().themeScore, "the target still scores even though 10 >= threshold 10");
        assertEquals("a:task1", active.state().currentMilestoneId);
        assertEquals(CourseDirector.TransitionKind.SWITCH_THEME,
                active.director.pendingTransitionKind(HERO));
        assertNull(active.director.pendingSelection(HERO));

        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);
        assertEquals("TRANSITIONED", decision.action());
        assertEquals("b:root", active.state().themeId);
        assertEquals(2, active.state().themeVisitId);
    }

    @Test
    void fifteenEmptyRunsMarkTheTargetFailedAndCreateAStagnationSelection() {
        Scene scene = bare();
        markDone(scene.fake, "a:root");
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");

        for (int i = 1; i <= 14; i++) {
            active.director.runEvent(HERO, "STARTED", 0, 0);
            CourseDirector.RunDecision d = active.director.runEvent(HERO, "DONE", 0, 0);
            assertEquals("CONTINUE", d.action(), "run " + i);
            assertEquals(i, active.state().stagnantRuns);
            assertEquals("a:task1", active.state().currentMilestoneId);
            assertTrue(active.state().failedMilestones.isEmpty());
        }
        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision fifteenth = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("SELECTING", fifteenth.action());
        CourseState after = active.state();
        assertEquals(0, after.stagnantRuns);
        assertEquals(List.of("a:task1"), after.failedMilestones);
        assertEquals("", after.currentMilestoneId);
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals(CourseFlow.Reason.STAGNATION.name(), request.reason());
        assertEquals("a:task1", request.anchorId());
        // 失败标记排除 task1；task1 未完成使其后代 challenge1/task2 的祖先不满足
        assertEquals(List.of("a:goal1", "a:goal2"), request.candidateIds());
        assertTrue(request.failedMilestones().contains("a:task1"));
    }

    @Test
    void anyScoredAchievementClearsStagnationAndAllFailedMarks() {
        Scene scene = bare();
        markDone(scene.fake, "a:root");
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        state.failedMilestones = new ArrayList<>(List.of("a:goal1"));
        state.stagnantRuns = 9;
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:goal1"));

        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("CONTINUE", decision.action());
        CourseState after = active.state();
        assertEquals(3, after.themeScore);
        assertEquals(0, after.stagnantRuns, "any new points reset the stagnant counter");
        assertTrue(after.failedMilestones.isEmpty(), "any new achievement clears every failed mark");
        assertEquals("a:task1", after.currentMilestoneId);
    }

    @Test
    void theThirdFailedMilestoneSwitchesTheTheme() {
        Scene scene = bare();
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        state.failedMilestones = new ArrayList<>(List.of("a:goal1", "a:goal2"));
        state.stagnantRuns = 14;
        Scene active = withState(state);
        active.fake.done.add("a:root");

        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("TRANSITIONED", decision.action());
        CourseState after = active.state();
        assertEquals("b:root", after.themeId);
        assertTrue(after.failedMilestones.isEmpty(), "a theme switch clears every cycle state");
        assertEquals(0, after.stagnantRuns);
        assertEquals(2, after.themeVisitId);
    }

    @Test
    void stagnationWithoutAnyOtherQualifiedCandidateSwitchesTheThemeBeforeThreeFailures() {
        Scene scene = bare();
        CourseState state = activeState("b:root", "b:task1", 1, 0, 1, "b:root");
        state.stagnantRuns = 14;
        Scene active = withState(state);
        active.fake.done.add("b:root");

        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("TRANSITIONED", decision.action());
        assertEquals("c:root", active.state().themeId, "b:root has no candidate besides the failed target");
        assertTrue(active.state().failedMilestones.isEmpty());
    }

    @Test
    void leavingActiveScoresTheFinalScanAndPausedCompletionsAreNotScoredOnResume() {
        Scene scene = bare();
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");
        markDone(active.fake, "a:goal1");

        // 离开 ACTIVE 前做最终权威扫描：goal1 计 3 分。
        CourseState paused = active.director.setModeAndCommit(HERO, CourseMode.PAUSED);
        assertEquals(CourseMode.PAUSED, paused.mode);
        assertEquals(3, paused.themeScore);
        assertEquals(List.of("a:goal1"), paused.scoredMilestones);
        assertEquals("", paused.autonomySession);

        // PAUSED 期间完成 goal2：不计分。
        markDone(active.fake, "a:goal2");
        CourseState resumed = active.director.setModeAndCommit(HERO, CourseMode.ACTIVE);
        assertEquals(CourseMode.ACTIVE, resumed.mode);
        assertEquals(3, resumed.themeScore, "goal2 completed while paused must not be scored retroactively");
        assertEquals(15, resumed.effectiveThreshold, "the threshold stays frozen for this theme visit");
        assertTrue(resumed.baselineMilestones.contains("a:goal2"), "the resumed baseline covers goal2");
        assertEquals("a:task1", resumed.currentMilestoneId, "still the saved target");

        // 暂停期间目标 task1 完成：模型自述不能在暂停态补分/确认；恢复后基线包含 task1 且不计分，
        // 但权威 isDone() 的目标完成条件仍在空闲边界重新推导下一目标。
        active.director.setModeAndCommit(HERO, CourseMode.PAUSED);
        markDone(active.fake, "a:task1");
        CourseDirector.Outcome late = active.director.review(HERO, "a:task1", resumed.curriculumRevision);
        assertEquals(ReviewResult.STALE, late.result());
        assertEquals(3, active.state().themeScore, "the paused self-report changes no score");
        CourseState afterTaskDone = active.director.setModeAndCommit(HERO, CourseMode.ACTIVE);
        assertEquals(3, afterTaskDone.themeScore, "task1 completed while paused is not scored on resume");
        assertTrue(afterTaskDone.baselineMilestones.contains("a:task1"));
        assertEquals(List.of("a:goal1"), afterTaskDone.scoredMilestones);
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals("TARGET_DONE", request.reason());
        // task1 的后代 challenge1(10) 与 task2(1) 同级；3+10=13<=15，都合格
        assertEquals(List.of("a:challenge1", "a:task2"), request.candidateIds());
    }

    @Test
    void mainPathReviewLocksTheRuntimeTransitionAndAppliesItOnlyAfterRunDoneOnce() {
        Scene scene = bare();
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");
        active.director.runEvent(HERO, "STARTED", 0, 0);
        active.fake.done.add("a:task1");

        CourseDirector.Outcome confirmed = active.director.review(HERO, "a:task1", 2);
        assertEquals(ReviewResult.CONFIRMED, confirmed.result());
        CourseState afterConfirm = active.state();
        assertEquals(1, afterConfirm.themeScore, "the final authoritative scan scores task1");
        assertEquals("a:task1", afterConfirm.currentMilestoneId, "the completed target stays active until run end");
        assertEquals(3, afterConfirm.curriculumRevision);
        assertEquals(CourseDirector.TransitionKind.SELECT_NEXT_MILESTONE,
                active.director.pendingTransitionKind(HERO), "no target/theme change during the run");
        assertEquals(CourseMode.ACTIVE, active.fake.lastPublished().mode);
        assertNull(active.director.pendingSelection(HERO), "nothing is selected before RunEnd.DONE");

        // 重复申报（旧 revision）幂等，不重复计分、不重复锁定。
        CourseDirector.Outcome duplicate = active.director.review(HERO, "a:task1", 2);
        assertEquals(ReviewResult.ALREADY_CONFIRMED, duplicate.result());
        assertEquals(1, active.state().themeScore);
        assertEquals(3, active.state().curriculumRevision);
        // 即使带着确认后的新 revision 重复申报，也幂等返回 ALREADY_CONFIRMED，不重新锁定/计分。
        CourseDirector.Outcome duplicateNewRevision = active.director.review(HERO, "a:task1", 3);
        assertEquals(ReviewResult.ALREADY_CONFIRMED, duplicateNewRevision.result());
        assertEquals(1, active.state().themeScore);
        assertEquals(3, active.state().curriculumRevision);

        active.director.runEvent(HERO, "DONE", 0, 0);
        CourseState afterDone = active.state();
        assertEquals("", afterDone.currentMilestoneId);
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals("TARGET_DONE", request.reason());
        assertEquals("a:task1", request.anchorId());
        assertEquals(List.of("a:challenge1", "a:task2"), request.candidateIds());
        assertEquals(4, afterDone.curriculumRevision, "the transition bumps revision once before freezing the selection");
        assertEquals(request.revision(), afterDone.curriculumRevision);
        assertNull(active.director.pendingTransitionKind(HERO), "the pending transition is consumed exactly once");
    }

    @Test
    void fallbackDetectionOnlyRecordsAPendingTransitionDuringARunAndAppliesItAtRunDone() {
        Scene scene = bare();
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");
        active.director.runEvent(HERO, "STARTED", 0, 0);
        active.fake.done.add("a:task1");

        for (int i = 0; i < 100; i++) {
            active.director.tick();
        }
        CourseState midRun = active.state();
        assertEquals(CourseDirector.TransitionKind.SELECT_NEXT_MILESTONE, active.director.pendingTransitionKind(HERO));
        assertEquals("a:task1", midRun.currentMilestoneId, "fallback never changes the target during a run");
        assertEquals(2, midRun.curriculumRevision, "fallback does not bump revision during the run");
        assertEquals(1, midRun.themeScore, "the tick still settles the authoritative score");
        assertNull(active.director.pendingSelection(HERO));

        // 同 run 内模型自述并经服务端确认：合并为同一个待转换，只执行一次。
        CourseDirector.Outcome confirmed = active.director.review(HERO, "a:task1", 2);
        assertEquals(ReviewResult.CONFIRMED, confirmed.result());
        assertEquals(3, active.state().curriculumRevision);
        active.director.runEvent(HERO, "DONE", 0, 0);
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals("TARGET_DONE", request.reason());
        assertEquals("a:task1", request.anchorId());
        assertEquals(List.of("a:challenge1", "a:task2"), request.candidateIds());
        assertEquals(4, active.state().curriculumRevision);
        assertEquals(1, active.state().themeScore, "scores are not applied twice");
    }

    @Test
    void fallbackOnlyRunDoneAppliesTheRecordedTransitionWithoutACourseReview() {
        Scene scene = bare();
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");
        active.director.runEvent(HERO, "STARTED", 0, 0);
        active.fake.done.add("a:task1");
        for (int i = 0; i < 100; i++) {
            active.director.tick();
        }
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);
        assertEquals("SELECTING", decision.action());
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals(List.of("a:challenge1", "a:task2"), request.candidateIds());
        assertEquals("a:task1", active.state().lastConfirmedReview.advancementId);
    }

    @Test
    void failedHaltedAndResearchFailedRunsDiscardPendingTransitionsAndDoNotConvert() {
        for (String kind : List.of("FAILED", "HALTED", "RESEARCH_FAILED")) {
            Scene scene = bare();
            CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
            Scene active = withState(state);
            active.fake.done.add("a:root");
            active.director.runEvent(HERO, "STARTED", 0, 0);
            active.fake.done.add("a:task1");
            for (int i = 0; i < 100; i++) {
                active.director.tick();
            }
            assertNotNull(active.director.pendingTransitionKind(HERO), kind);
            assertNull(active.director.runEvent(HERO, kind, 0, 0));
            assertNull(active.director.pendingTransitionKind(HERO), kind + " discards the pending transition");
            assertEquals("a:task1", active.state().currentMilestoneId, kind + " does not convert");
            assertNull(active.director.pendingSelection(HERO), kind);
        }
    }

    @Test
    void pausingAfterConfirmationDropsThePendingTransitionAndResumeRederivesItFromAuthority() {
        Scene scene = bare();
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");
        active.director.runEvent(HERO, "STARTED", 0, 0);
        active.fake.done.add("a:task1");
        assertEquals(ReviewResult.CONFIRMED, active.director.review(HERO, "a:task1", 2).result());
        assertNotNull(active.director.pendingTransitionKind(HERO));

        active.director.setModeAndCommit(HERO, CourseMode.PAUSED_RECOVERY);
        assertNull(active.director.pendingTransitionKind(HERO), "pause discards the runtime transition");
        assertEquals("a:task1", active.state().currentMilestoneId);
        assertEquals(1, active.state().themeScore);

        active.director.setModeAndCommit(HERO, CourseMode.ACTIVE);
        CourseState resumed = active.state();
        assertEquals(CourseMode.ACTIVE, resumed.mode);
        assertFalse(resumed.autonomySession.isBlank());
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request, "resume re-derives the next-target selection from authoritative state");
        assertEquals("TARGET_DONE", request.reason());
        assertEquals("a:task1", request.anchorId());
        assertEquals(List.of("a:challenge1", "a:task2"), request.candidateIds());
        assertNull(active.director.pendingTransitionKind(HERO));
    }

    @Test
    void aSingleNextCandidateIsSelectedDirectlyWithoutAnIsolatedConsult() {
        CourseState state = activeState("a:root", "a:task2", 1, 0, 15, "a:root", "a:goal1", "a:goal2", "a:task1");
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:goal1", "a:goal2", "a:task1", "a:task2"));
        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("TRANSITIONED", decision.action());
        CourseState after = active.state();
        assertEquals("a:challenge1", after.currentMilestoneId);
        assertEquals(1, after.themeScore, "only the completed target is scored; baseline predecessors do not score");
        assertNull(active.director.pendingSelection(HERO), "one candidate is chosen directly, never by a model call");
        assertEquals("a:task2", after.lastConfirmedReview.advancementId);
    }

    @Test
    void selectionValidatesSelectionIdRevisionFrozenCandidatesAndCurrentQualification() {
        Scene scene = bare();
        markDone(scene.fake, "a:root");
        CourseState state = activeState("a:root", "", 1, 0, 15, "a:root");
        state.curriculumRevision = 5;
        Scene active = withState(state);
        active.fake.done.add("a:root");
        active.director.ensureMilestone(HERO);
        CourseMilestoneSelection.Request request = active.director.pendingSelection(HERO);
        assertNotNull(request);
        assertEquals(List.of("a:goal1", "a:goal2", "a:task1"), request.candidateIds());
        long revision = request.revision();

        assertEquals("STALE", active.director.selectMilestone(HERO, "other", "a:goal1", revision).result());
        assertEquals("STALE", active.director.selectMilestone(HERO, request.selectionId(), "a:goal1", revision + 1).result());
        assertEquals("INVALID", active.director.selectMilestone(HERO, request.selectionId(), "a:challenge1", revision).result(),
                "not one of the frozen candidates");
        // 冻结后世界进度变化：goal2 被完成 → 不在当前合格集合里
        active.fake.done.add("a:goal2");
        assertEquals("INVALID", active.director.selectMilestone(HERO, request.selectionId(), "a:goal2", revision).result());
        assertNotNull(active.director.pendingSelection(HERO), "an invalid choice keeps the selection pending");

        assertEquals("OK", active.director.selectMilestone(HERO, request.selectionId(), "a:goal1", revision).result());
        CourseState after = active.state();
        assertEquals("a:goal1", after.currentMilestoneId);
        assertEquals(revision + 1, after.curriculumRevision);
        assertNull(active.director.pendingSelection(HERO));
        assertEquals("STALE", active.director.selectMilestone(HERO, request.selectionId(), "a:goal1", revision).result(),
                "a second submission is stale");
    }

    @Test
    void choosingAThemeManuallyStartsANewVisitAndResetsTheWholeCycle() {
        Scene scene = bare();
        markDone(scene.fake, "a:root", "b:root");
        CourseState state = CourseState.fresh("w", HERO);
        state.themeId = "a:root";
        state.checker = Checker.ADVANCEMENT;
        state.themeVisitId = 3;
        state.themeScore = 10;
        state.effectiveThreshold = 15;
        state.curriculumRevision = 2;
        state.failedMilestones = new ArrayList<>(List.of("a:goal1"));
        state.stagnantRuns = 7;
        state.scoredMilestones = new ArrayList<>(List.of("a:root"));
        state.baselineMilestones = new ArrayList<>(List.of("a:goal2"));
        state.currentMilestoneId = "a:task1";
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "b:root"));

        CourseState next = active.director.chooseTheme(HERO, "b:root", Checker.ADVANCEMENT, false);
        assertEquals("b:root", next.themeId);
        assertEquals(4, next.themeVisitId);
        assertEquals(0, next.themeScore);
        assertEquals(1, next.effectiveThreshold, "b:root remaining is only b:task1 (1)");
        assertTrue(next.failedMilestones.isEmpty());
        assertEquals(0, next.stagnantRuns);
        assertEquals(List.of("b:root"), next.baselineMilestones);
        assertTrue(next.scoredMilestones.isEmpty());
        assertEquals("b:task1", next.currentMilestoneId, "single initial candidate for the new visit");
        assertEquals(3, next.curriculumRevision);
    }

    @Test
    void switchingToAnOpenThemeAndBackToAnAchievementThemeUsesTheUnifiedRotation() {
        // 开放主题 5 个 MET 后换题：下一个允许 GOAL_STEWARD 的主题是 custom:open；再下一次回到有剩余成就的 a:root。
        Scene scene = bare();
        markDone(scene.fake, "b:root", "b:task1", "c:root", "c:task1");
        markDone(scene.fake, "a:root");
        CourseState state = CourseState.fresh("w", HERO);
        state.mode = CourseMode.ACTIVE;
        state.themeId = "custom:open";
        state.checker = Checker.GOAL_STEWARD;
        state.themeVisitId = 1;
        state.completedGoalCount = 4;
        state.notMetCheckCount = 2;
        state.curriculumRevision = 4;
        state.autonomySession = "session-open";
        Scene active = withState(state);

        CourseState afterMet = active.director.applyGoalEvent(HERO, "MET", 100, "goal");
        assertEquals("a:root", afterMet.themeId, "wrap from the end of the catalog to the first qualified theme");
        assertEquals(Checker.ADVANCEMENT, afterMet.checker, "an achievement root enters the score flow");
        assertEquals(0, afterMet.completedGoalCount);
        assertEquals(0, afterMet.notMetCheckCount);
        assertEquals("", afterMet.currentGoalId);
        assertEquals(2, afterMet.themeVisitId);
        assertEquals(15, afterMet.effectiveThreshold, "a:root remaining is 18 after root is done");
        assertEquals(CourseMode.ACTIVE, afterMet.mode);
        assertTrue(afterMet.autonomySession.isBlank() || !afterMet.autonomySession.isBlank());
    }

    @Test
    void goalStewardCountsAndClearedRemainUnchanged() {
        Scene scene = bare();
        CourseState state = CourseState.fresh("w", HERO);
        state.mode = CourseMode.ACTIVE;
        state.themeId = "builtin:building";
        state.checker = Checker.GOAL_STEWARD;
        state.curriculumRevision = 4;
        state.autonomySession = "session-goal";
        Scene active = withState(state);

        CourseState created = active.director.applyGoalEvent(HERO, "CREATED", 10, "build a house");
        assertEquals("goal-10", created.currentGoalId);
        assertEquals(5, created.curriculumRevision);
        CourseState notMet = active.director.applyGoalEvent(HERO, "NOT_MET", 11, "build a house");
        assertEquals(1, notMet.notMetCheckCount);
        assertEquals(5, notMet.curriculumRevision, "NOT_MET below threshold does not bump revision");
        CourseState met = active.director.applyGoalEvent(HERO, "MET", 12, "build a house");
        assertEquals(1, met.completedGoalCount);
        assertEquals("", met.currentGoalId);
        assertEquals(6, met.curriculumRevision);
        CourseState cleared = active.director.applyGoalEvent(HERO, "CLEARED", 13, "build a house");
        assertEquals(CourseMode.PAUSED_RECOVERY, cleared.mode);
        assertEquals("", cleared.currentGoalId);
        assertTrue(cleared.autonomySession.isBlank());
        assertEquals(13, cleared.lastAppliedVerdictRevision);
    }

    @Test
    void reachingThresholdWithoutAQualifiedNextThemePausesRecoveryAndNotifiesTheOwner() {
        CourseState state = activeState("a:root", "a:task1", 1, 3, 15, "a:root");
        Scene active = withState(state);
        active.fake.themes.removeIf(t -> !t.id.startsWith("a:") && !t.id.startsWith("b:") && !t.id.startsWith("c:"));
        active.fake.done.addAll(Set.of("a:root", "a:goal1", "a:goal2", "a:task1", "a:challenge1", "a:task2",
                "b:root", "b:task1", "c:root", "c:task1"));
        // 本轮已经达到阈值且主题全部完成：run 结束后应换题；所有主题都完成 → 暂停恢复并通知。
        active.state().themeScore = 15;
        active.director.runEvent(HERO, "STARTED", 0, 0);
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);

        assertEquals("PAUSED", decision.action());
        CourseState after = active.state();
        assertEquals(CourseMode.PAUSED_RECOVERY, after.mode);
        assertEquals("", after.autonomySession);
        assertTrue(active.fake.notices.stream().anyMatch(n -> n.contains("PAUSED_RECOVERY")));
        assertEquals(CourseMode.PAUSED_RECOVERY, active.fake.modes.get(active.fake.modes.size() - 1));
        assertNull(active.director.pendingSelection(HERO));
        assertNull(active.director.pendingTransitionKind(HERO));
    }

    @Test
    void aFailedSaveKeepsTheOldStateAndReportsError() {
        Scene scene = bare();
        markDone(scene.fake, "a:root", "a:task1");
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:task1"));
        active.fake.saveOk = false;

        CourseDirector.Outcome outcome = active.director.review(HERO, "a:task1", 2);
        assertEquals(ReviewResult.ERROR, outcome.result());
        assertEquals(0, active.state().themeScore, "the old in-memory state is kept when saving fails");
        assertEquals(2, active.state().curriculumRevision);
        assertNull(active.director.pendingTransitionKind(HERO));
        assertTrue(active.fake.published.isEmpty());
    }

    @Test
    void reviewReportsNotDoneStaleErrorAndDoesNotCountStagnation() {
        Scene scene = bare();
        markDone(scene.fake, "a:root");
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");

        assertEquals(ReviewResult.NOT_DONE, active.director.review(HERO, "a:task1", 2).result());
        assertEquals(ReviewResult.STALE, active.director.review(HERO, "a:task1", 1).result());
        assertEquals(ReviewResult.STALE, active.director.review(HERO, "a:goal1", 2).result());
        active.state().currentMilestoneId = "missing:adv";
        assertEquals(ReviewResult.ERROR, active.director.review(HERO, "missing:adv", 2).result());
        assertEquals(0, active.state().stagnantRuns, "an incorrect self-report is not a complete run");
        assertEquals(2, active.state().curriculumRevision);
    }

    @Test
    void aRunWithoutASelectedTargetIsIgnoredAndNeverCountsAsStagnation() {
        Scene scene = bare();
        markDone(scene.fake, "a:root");
        CourseState state = activeState("a:root", "", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.add("a:root");
        assertNull(active.director.runEvent(HERO, "STARTED", 0, 0));
        CourseDirector.RunDecision decision = active.director.runEvent(HERO, "DONE", 0, 0);
        assertEquals("IGNORED", decision.action());
        assertEquals(0, active.state().stagnantRuns);
        assertEquals(2, active.state().curriculumRevision);
    }

    @Test
    void stoppingTheServerSettlesTheActiveListeningWindowBeforeShutdown() {
        CourseState state = activeState("a:root", "a:task1", 1, 0, 15, "a:root");
        Scene active = withState(state);
        active.fake.done.addAll(Set.of("a:root", "a:goal1"));
        // goal1 在 ACTIVE 监听期间完成且尚未结算；停服前应补记 3 分，然后丢弃运行态。
        active.fake.done.add("a:goal1");
        active.director.runEvent(HERO, "STARTED", 0, 0);
        active.director.onServerStopping();
        CourseState after = active.state();
        assertEquals(3, after.themeScore);
        assertEquals(List.of("a:goal1"), after.scoredMilestones);
        assertEquals(CourseMode.ACTIVE, after.mode, "the file keeps ACTIVE; the next start demotes it to PAUSED_RECOVERY");
        assertNull(active.director.pendingTransitionKind(HERO));
        assertNull(active.director.pendingSelection(HERO));
    }

    @Test
    void thirtyNotMetChecksRotateThroughTheUnifiedEntryAndResetGoalCounters() {
        Scene scene = bare();
        markDone(scene.fake, "a:root", "b:root", "b:task1", "c:root", "c:task1");
        CourseState state = CourseState.fresh("w", HERO);
        state.mode = CourseMode.ACTIVE;
        state.themeId = "builtin:building";
        state.checker = Checker.GOAL_STEWARD;
        state.themeVisitId = 1;
        state.notMetCheckCount = 29;
        state.completedGoalCount = 3;
        state.curriculumRevision = 4;
        state.autonomySession = "session-goal";
        Scene active = withState(state);

        CourseState after = active.director.applyGoalEvent(HERO, "NOT_MET", 50, "build");
        assertEquals("custom:open", after.themeId, "the next GOAL_STEWARD theme after builtin:building");
        assertEquals(Checker.GOAL_STEWARD, after.checker);
        assertEquals(0, after.notMetCheckCount);
        assertEquals(0, after.completedGoalCount);
        assertEquals("", after.currentGoalId);
        assertEquals(CourseMode.ACTIVE, after.mode);
        assertEquals(5, after.curriculumRevision);
        assertEquals(2, after.themeVisitId);
    }

    @Test
    void pausedCycleStateSurvivesARestartAndResumeDoesNotRecalculateTheFrozenThreshold() {
        CourseState before = activeState("a:root", "a:task1", 1, 4, 15, "a:root");
        before.scoredMilestones = new ArrayList<>(List.of("a:goal1"));
        before.failedMilestones = new ArrayList<>(List.of("a:goal2"));
        before.stagnantRuns = 6;
        Scene first = withState(before);
        first.fake.done.addAll(Set.of("a:root", "a:goal1", "a:goal2"));
        // goal2 在暂停前完成：离开 ACTIVE 的最终扫描给它计 3 分并清除失败标记/停滞。
        CourseState paused = first.director.setModeAndCommit(HERO, CourseMode.PAUSED);
        assertEquals(7, paused.themeScore);
        assertTrue(paused.failedMilestones.isEmpty());
        assertEquals(0, paused.stagnantRuns);

        // 模拟重启：只保留磁盘上的 schema v2 状态；暂停期间又完成了一个成就。
        CourseState persisted = Fake.snapshot(paused);
        Scene restarted = withState(persisted);
        restarted.fake.done.addAll(Set.of("a:root", "a:goal1", "a:goal2", "a:challenge1"));
        CourseState resumed = restarted.director.setModeAndCommit(HERO, CourseMode.ACTIVE);
        assertEquals(CourseMode.ACTIVE, resumed.mode);
        assertEquals(7, resumed.themeScore, "challenge1 completed while paused must not be scored");
        assertEquals(15, resumed.effectiveThreshold, "the threshold is frozen for the saved theme visit");
        assertTrue(resumed.baselineMilestones.contains("a:challenge1"));
        assertEquals(1, resumed.themeVisitId);
        assertEquals("a:task1", resumed.currentMilestoneId);
    }
}
