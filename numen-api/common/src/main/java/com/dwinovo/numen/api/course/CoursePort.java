package com.dwinovo.numen.api.course;

import java.util.function.Consumer;

/**
 * 主人客户端上课程协调器暴露给工具与循环的端口。工具在调用发生时向它绑定当前课程快照并提交审核；
 * 审核结果由服务端的权威 {@code isDone()} 决定。
 */
public interface CoursePort {

    /** 调用时刻的课程快照；当前没有可推进的课程时返回空串 advancementId / 0 revision。 */
    Snapshot snapshot();

    /**
     * 用调用这一刻绑定的快照向服务端提交 CourseReview。恰好回调一次（成功、失败、超时都给出可见结果）。
     */
    void review(Consumer<Outcome> done);

    /** 课程协调器是否处于可申报的活跃状态。 */
    default boolean available() {
        Snapshot s = snapshot();
        return s != null && !s.advancementId().isBlank();
    }

    record Snapshot(String advancementId, long revision) {}

    record Outcome(ReviewResult result, String message, String advancementId, long revision, boolean completed) {}
}
