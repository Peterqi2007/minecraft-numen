package com.dwinovo.numen.api.agent.tool;

import com.dwinovo.numen.api.agent.llm.ToolOutcome;
import com.dwinovo.numen.api.course.CoursePort;
import com.dwinovo.numen.api.course.ReviewResult;
import com.google.gson.JsonObject;

import java.util.Map;

/**
 * 固定成就课程的主推进路径：模型在 {@code <course>} 里看到当前 advancement 后调用它申报完成。
 * 工具在调用这一刻绑定 {@code (companion, advancementId, curriculumRevision)} 快照；服务端重新读取
 * {@code AdvancementProgress.isDone()} 并提交状态。结果五类：CONFIRMED / NOT_DONE / ERROR /
 * ALREADY_CONFIRMED / STALE。
 */
public final class CourseReviewTool implements NumenTool {

    public static final String NAME = "CourseReview";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Declares that the current course milestone looks finished and asks the host to verify it against the "
                + "server's authoritative progress.\n"
                + "- Call it only when the <course> advancement has <completed>true</completed> or you have just "
                + "observed the advancement being awarded.\n"
                + "- It takes no arguments. The host binds the current advancement and course revision when you call it.\n"
                + "- The server first settles this theme's score, then checks the target with isDone(). Possible replies: "
                + "CONFIRMED or ALREADY_CONFIRMED — the milestone is confirmed and this run enters its closing state; "
                + "reply to your owner with one short plain-text message and call NO tools in this run. The next "
                + "milestone or theme is chosen only after this run ends. NOT_DONE — the server reports the milestone "
                + "is not finished yet; keep working. ERROR — saving the confirmation failed; stop and explain. STALE — "
                + "the course changed; read the new <course> in your next turn.\n"
                + "- Call it alone, never in the same tool batch as Lua, TodoWrite or any other tool.";
    }

    @Override
    public ToolHints hints() {
        return new ToolHints("Review course milestone", false, false, true, false);
    }

    @Override
    public Map<String, Object> parameterSchema() {
        return Schema.none();
    }

    @Override
    public void invoke(ToolCall call) {
        CoursePort course = call.ctx() == null ? null : call.ctx().course();
        if (course == null || !course.available()) {
            call.complete(ToolOutcome.failure("No active course milestone to review right now."));
            return;
        }
        try {
            course.review(outcome -> call.complete(render(outcome)));
        } catch (RuntimeException e) {
            call.complete(ToolOutcome.failure("The course review could not be submitted: " + e.getMessage()));
        }
    }

    private static String render(CoursePort.Outcome outcome) {
        String head = outcome.result().name() + ": " + outcome.message();
        if (outcome.result() == ReviewResult.CONFIRMED || outcome.result() == ReviewResult.ALREADY_CONFIRMED) {
            head += "\nThe milestone is confirmed. Reply to your owner now in one short plain-text message, "
                    + "with no tool calls; the next course starts only after this run ends.";
        }
        if (outcome.result() == ReviewResult.NOT_DONE) {
            head = ToolOutcome.success(head);
        } else if (outcome.result() == ReviewResult.ERROR || outcome.result() == ReviewResult.STALE) {
            head = ToolOutcome.failure(head);
        } else {
            head = ToolOutcome.success(head);
        }
        return head;
    }

    @Override
    public String summary(JsonObject args) {
        return "review the current course milestone";
    }
}
