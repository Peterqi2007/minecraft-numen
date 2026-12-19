package com.dwinovo.numen.api.agent.loop;

import com.dwinovo.numen.api.agent.llm.ToolOutcome;
import com.dwinovo.numen.api.agent.provider.LlmToolCall;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class P3SeamsTest extends LoopHarness {

    @Test
    void guidanceIsOnlyTakenInsideARunAndMarkedDeliveredAfterTheRequest() {
        List<String> delivered = new ArrayList<>();
        String[] pending = {"<guidance>\ncheck the cave first\n</guidance>"};
        loop.guidance(new GuidancePort() {
            @Override
            public String take() {
                String text = pending[0];
                pending[0] = "";
                return text;
            }

            @Override
            public void delivered(String text) {
                delivered.add(text);
            }
        });

        assertTrue(delivered.isEmpty(), "idle guidance does not start a run or get sent");
        assertTrue(model.calls.isEmpty());
        ownerSays("go");
        assertEquals(1, model.calls.size());
        assertTrue(model.last().lastUser().contains("check the cave first"), model.last().lastUser());
        assertEquals(1, delivered.size());
    }

    @Test
    void blockedGuidanceIsNotTakenAtClosingOrPausedBoundaries() {
        List<String> delivered = new ArrayList<>();
        boolean[] blocked = {true};
        loop.guidance(new GuidancePort() {
            @Override
            public String take() {
                return blocked[0] ? "<guidance>should not be sent</guidance>" : "ok";
            }

            @Override
            public void delivered(String text) {
                delivered.add(text);
            }

            @Override
            public boolean blocked() {
                return blocked[0];
            }
        });
        ownerSays("go");
        assertFalse(model.last().lastUser().contains("should not be sent"));
        assertTrue(delivered.isEmpty());
    }

    @Test
    void aTrustedResearchFailureEndsTheRunWithoutAnotherModelCall() {
        ownerSays("go");
        LlmToolCall first = tool("r1");
        LlmToolCall second = tool("r2");
        tools.trustedCalls.add("r1");
        model.last().callTools(first, second);
        assertEquals(1, model.calls.size());
        assertNotNull(tools.sink);

        tools.sink.finished(first, ToolOutcome.researchFailed("no search provider"));
        tools.sink.finished(second, ToolOutcome.failure("Not run: the run ended"));
        tools.sink.settled();

        assertEquals(1, model.calls.size(), "no model request after a run-level research failure");
        RunEnd end = eventsOf(LoopEvent.RunEnded.class).get(0).end();
        assertInstanceOf(RunEnd.ResearchFailed.class, end);
        assertEquals("no search provider", ((RunEnd.ResearchFailed) end).reason());
    }

    @Test
    void anOrdinaryFailureDoesNotEndTheRun() {
        ownerSays("go");
        LlmToolCall only = tool("r1");
        tools.trustedCalls.add("r1");
        model.last().callTools(only);
        tools.sink.finished(only, ToolOutcome.failure("ordinary failure"));
        tools.sink.settled();
        assertEquals(2, model.calls.size(), "ordinary failures keep the model loop going");
        assertTrue(eventsOf(LoopEvent.RunEnded.class).isEmpty());
    }
}
