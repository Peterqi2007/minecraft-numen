package com.dwinovo.numen.api.agent.goal;

/**
 * 一次长期目标判定的结构化结果。
 *
 * <p>它只报告权威点已经发生的事：谁的目标、目标的第几代（{@link #goalGeneration()}，每次设定或清除
 * 递增，用来丢弃旧目标的迟到结果）、判定是哪一类、以及给主人看的原因。课程层按这里的结果计数，
 * 不从聊天文本里猜判词，也不把不可判定、模型不可用或评估错误当作 {@code NOT_MET}。
 *
 * @param companion      这只同伴的名字（日志/事件身份）
 * @param goalGeneration 目标代数
 * @param objective      目标正文
 * @param kind           结果类别
 * @param reason         评估员给的理由或终止原因
 */
public record GoalVerdict(String companion, long goalGeneration, String objective, Kind kind, String reason) {

    public enum Kind {
        /** 评估员明确判为达成。 */
        MET,
        /** 评估员明确判为未达成。 */
        NOT_MET,
        /** 主人清除了目标（或清空上下文带走了它）。 */
        OWNER_CLEARED,
        /** 评估调用因为模型端点不可用没有发出。 */
        MODEL_UNAVAILABLE,
        /** 评估调用失败或其他运行错误。 */
        EVALUATION_ERROR,
        /** 评估器回复无法被严格解析。 */
        UNDECIDABLE
    }

    public GoalVerdict {
        objective = objective == null ? "" : objective;
        reason = reason == null ? "" : reason;
    }
}
