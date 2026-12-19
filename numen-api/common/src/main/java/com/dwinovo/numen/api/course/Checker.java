package com.dwinovo.numen.api.course;

/** 一个课程的检查方式。 */
public enum Checker {
    /** 固定成就课程：唯一完成判据是服务端 AdvancementProgress.isDone()。 */
    ADVANCEMENT,
    /** 开放主题课程：GoalSteward 的结构化判定结果。 */
    GOAL_STEWARD
}
