package com.dwinovo.numen.api.course;

/** 课程审核的纯判定（不碰 Minecraft 世界；服务端 CourseServer 在读取权威 isDone() 后调用）。 */
public final class CourseRules {

    private CourseRules() {}

    /** 非空表示审核就此结束；result 为 null 表示可以继续提交确认。 */
    public record Decision(ReviewResult result, String message) {}

    public static Decision precheck(CourseState state, String advancementId, long revision, boolean exists, boolean done) {
        if (advancementId == null || advancementId.isBlank()) {
            return new Decision(ReviewResult.STALE, "No advancement was bound to this review.");
        }
        if (revision != state.curriculumRevision) {
            if (state.hasConfirmedReview(advancementId, revision)) {
                return new Decision(ReviewResult.ALREADY_CONFIRMED,
                        "This milestone was already confirmed for that course revision.");
            }
            return new Decision(ReviewResult.STALE,
                    "The course has moved on; read the current <course> and try again.");
        }
        if (!advancementId.equals(state.currentMilestoneId)) {
            return new Decision(ReviewResult.STALE, "The reviewed advancement is not the current milestone.");
        }
        if (!exists) {
            return new Decision(ReviewResult.ERROR, "The advancement does not exist in the server registry.");
        }
        if (!done) {
            return new Decision(ReviewResult.NOT_DONE, "The server reports this advancement is not done yet.");
        }
        if (state.checker != Checker.ADVANCEMENT) {
            return new Decision(ReviewResult.STALE,
                    "This theme is checked by GoalSteward, not by advancement review.");
        }
        return new Decision(null, "");
    }
}
