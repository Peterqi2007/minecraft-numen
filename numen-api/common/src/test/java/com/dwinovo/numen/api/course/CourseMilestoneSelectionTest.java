package com.dwinovo.numen.api.course;

import com.dwinovo.numen.api.agent.provider.AssistantTurn;
import com.dwinovo.numen.api.agent.provider.LlmToolCall;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseMilestoneSelectionTest {

    private static CourseMilestoneSelection.Request request() {
        return new CourseMilestoneSelection.Request("sel-1", "TARGET_DONE", "a:root", "a:root", "Theme A",
                3L, 12L, 4, 15, 10, 2, List.of("a:old"),
                List.of(new CourseMilestoneSelection.Candidate("a:one", "One", "first", 1, 1, "descendant"),
                        new CourseMilestoneSelection.Candidate("a:two", "Two", "second", 3, 2, "fallback")));
    }

    private static AssistantTurn turn(LlmToolCall... calls) {
        return new AssistantTurn("", List.of(calls), null);
    }

    @Test
    void theRequestRoundTripsThroughJsonAndKeepsTheFrozenCandidates() {
        CourseMilestoneSelection.Request original = request();
        CourseMilestoneSelection.Request back = CourseMilestoneSelection.fromJson(
                CourseMilestoneSelection.toJson(original));
        assertNotNull(back);
        assertEquals(original, back);
        assertEquals(List.of("a:one", "a:two"), back.candidateIds());
        assertNotNull(back.candidate("a:two"));
        assertEquals("", CourseMilestoneSelection.toJson(null));
        assertEquals(null, CourseMilestoneSelection.fromJson("not json"));
    }

    @Test
    void localizeRewritesThemeAndCandidateTextButNotIdsOrMetadata() {
        CourseMilestoneSelection.Request localized = request().localized(key -> "zh:" + key);
        assertEquals("zh:Theme A", localized.themeName());
        assertEquals("zh:One", localized.candidates().get(0).name());
        assertEquals("zh:first", localized.candidates().get(0).description());
        assertEquals("a:one", localized.candidates().get(0).id());
        assertEquals(3, localized.candidates().get(1).score());
        assertEquals(2, localized.candidates().get(1).level());
        assertEquals("fallback", localized.candidates().get(1).relation());
    }

    @Test
    void onlyACourseSelectMilestoneToolCallWithAFrozenCandidateCountsAsAChoice() {
        CourseMilestoneSelection.Request request = request();

        assertEquals("a:two", CourseMilestoneSelection.parseChoice(turn(new LlmToolCall("c1",
                CourseMilestoneSelection.TOOL_NAME, "{\"advancementId\":\"a:two\"}")), request));
        assertEquals("", CourseMilestoneSelection.parseChoice(turn(new LlmToolCall("c1",
                CourseMilestoneSelection.TOOL_NAME, "{\"advancementId\":\"not:frozen\"}")), request));
        assertEquals("", CourseMilestoneSelection.parseChoice(turn(new LlmToolCall("c1",
                CourseMilestoneSelection.TOOL_NAME, "{\"advancementId\":\"\"}")), request));
        assertEquals("", CourseMilestoneSelection.parseChoice(turn(new LlmToolCall("c1",
                CourseMilestoneSelection.TOOL_NAME, "{\"id\":\"a:one\"}")), request));
        assertEquals("", CourseMilestoneSelection.parseChoice(turn(new LlmToolCall("c1",
                "SomeOtherTool", "{\"advancementId\":\"a:one\"}")), request));
        // 自然语言里写的选择不生效
        assertEquals("", CourseMilestoneSelection.parseChoice(
                new AssistantTurn("I choose a:one and a:two.", List.of(), null), request));
        assertEquals("", CourseMilestoneSelection.parseChoice(turn(), request));
        assertEquals("", CourseMilestoneSelection.parseChoice(null, request));
    }

    @Test
    void theSelectionPackCarriesCourseStatusCandidatesAndTheIsolatedTaskInstruction() {
        String pack = CourseMilestoneSelection.packText(request());
        assertTrue(pack.contains("<course_selection_task>"), pack);
        assertTrue(pack.contains(CourseMilestoneSelection.TOOL_NAME), pack);
        assertTrue(pack.contains("<theme id=\"a:root\" name=\"Theme A\"/>"), pack);
        assertTrue(pack.contains("<reason>TARGET_DONE</reason>"), pack);
        assertTrue(pack.contains("<score>4</score>") && pack.contains("<threshold>15</threshold>")
                && pack.contains("<remaining_score>10</remaining_score>"), pack);
        assertTrue(pack.contains("<anchor>a:root</anchor>"), pack);
        assertTrue(pack.contains("<failed_milestones>a:old</failed_milestones>"), pack);
        assertTrue(pack.contains("<stagnant_runs>2</stagnant_runs>"), pack);
        assertTrue(pack.contains("id=\"a:one\" score=\"1\" level=\"1\" relation=\"descendant\""), pack);
        assertTrue(pack.contains("<name>One</name>") && pack.contains("<description>first</description>"), pack);
        assertFalse(pack.toLowerCase().contains("research summary"), "no research brief is injected");
    }

    @Test
    void theSelectionToolIsNamedAndDescribesOneRequiredCandidateId() {
        com.dwinovo.numen.api.agent.tool.CourseSelectMilestoneTool tool =
                new com.dwinovo.numen.api.agent.tool.CourseSelectMilestoneTool();
        assertEquals(CourseMilestoneSelection.TOOL_NAME, tool.name());
        assertTrue(tool.description().contains("advancementId"));
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> schema = tool.parameterSchema();
        assertTrue(schema.containsKey("properties") && schema.containsKey("required"), schema.toString());
        assertEquals(List.of("advancementId"), schema.get("required"));
    }
}
