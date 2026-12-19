package com.dwinovo.numen.api.agent.goal;

import com.dwinovo.numen.api.agent.inbox.EventQueue;
import com.dwinovo.numen.api.agent.inbox.EventTypes;
import com.dwinovo.numen.api.agent.loop.LoopHarness;
import com.dwinovo.numen.api.agent.loop.ModelOutcome;
import com.dwinovo.numen.api.agent.provider.AssistantTurn;
import com.dwinovo.numen.api.agent.provider.Usage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GoalVerdictTest extends LoopHarness {

    private final List<GoalVerdict> verdicts = new ArrayList<>();
    private GoalSteward goals;

    @BeforeEach
    void wire() {
        goals = new GoalSteward("test", loop, transcript, inbox, () -> "<runtime_state/>", () -> false);
        goals.onVerdict(verdicts::add);
        loop.subscribe(goals::on);
    }

    private void judge(String line) {
        GoalState goal = GoalState.of("get iron", T0);
        assertTrue(goals.set(goal));
        loop.produce(List.of(new EventQueue.Entry(EventTypes.QUERY, EventQueue.query("/goal get iron", 0L,
                "player@000001 (Owner)"), 0, false),
                new EventQueue.Entry(EventTypes.GOAL_DIRECTIVE, GoalPrompts.directive("get iron"), 0, false)));
        model.last().say("working");
        model.last().onDone().accept(new ModelOutcome.Answered(new AssistantTurn(line, List.of(), null),
                new Usage(10, 5, 0, 0)));
    }

    @Test
    void metAndNotMetAreReportedWithGeneration() {
        judge("MET: iron is in the pack");
        assertEquals(GoalVerdict.Kind.MET, verdicts.get(0).kind());
        assertTrue(verdicts.get(0).goalGeneration() > 0);
        verdicts.clear();
        judge("NOT_MET: still missing 30");
        assertEquals(GoalVerdict.Kind.NOT_MET, verdicts.get(0).kind());
    }

    @Test
    void ambiguousAnswersAreUndecidableAndDoNotCountAsNotMet() {
        judge("METADATA: looks fine");
        assertEquals(GoalVerdict.Kind.UNDECIDABLE, verdicts.get(0).kind());
        assertNotNull(goals.goal(), "goal is kept, not treated as failed");
        assertEquals(1, goals.goal().turnsExecuted(), "only the initial set counted a turn; undecidable adds no check");
    }

    @Test
    void clearEmitsOwnerCleared() {
        judge("MET: done");
        verdicts.clear();
        goals.clear("owner cleared");
        assertTrue(verdicts.isEmpty(), "nothing to clear after MET");
        GoalState goal = GoalState.of("build", T0);
        goals.set(goal);
        goals.clear("owner cleared");
        assertEquals(GoalVerdict.Kind.OWNER_CLEARED, verdicts.get(0).kind());
    }
}
