package com.dwinovo.numen.api.agent.tool;

import com.dwinovo.numen.api.agent.llm.ToolOutcome;
import com.dwinovo.numen.api.course.CourseMilestoneSelection;
import com.google.gson.JsonObject;

import java.util.Map;

/**
 * 独立选题调用专用的课程选择工具：只在这条辅助调用里随请求发出，不登记进主工具表/主 AgentLoop。
 * 模型的选择由协调器读取，不经过 {@link #invoke}；主循环里出现它也不是合法调用。
 */
public final class CourseSelectMilestoneTool implements NumenTool {

    public static final String NAME = CourseMilestoneSelection.TOOL_NAME;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Selects exactly one milestone for the current fixed-achievement course theme from the frozen candidate "
                + "list in <course_selection>. Pass the candidate's advancementId unchanged. Call this tool once; "
                + "free text is not a selection.";
    }

    @Override
    public ToolHints hints() {
        return new ToolHints("Select course milestone", false, false, true, false);
    }

    @Override
    public Map<String, Object> parameterSchema() {
        return Schema.object().string("advancementId", "The id of one candidate listed in <course_selection>.").build();
    }

    @Override
    public void invoke(ToolCall call) {
        call.complete(ToolOutcome.failure("CourseSelectMilestone is only accepted from the isolated course selection call."));
    }

    @Override
    public String summary(JsonObject args) {
        String id = args != null && args.has("advancementId") && args.get("advancementId").isJsonPrimitive()
                ? args.get("advancementId").getAsString() : "";
        return "select course milestone " + id;
    }
}
