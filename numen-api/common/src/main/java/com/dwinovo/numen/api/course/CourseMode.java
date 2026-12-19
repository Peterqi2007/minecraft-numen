package com.dwinovo.numen.api.course;

/** 课程/自主模式的持久状态。 */
public enum CourseMode {
    DISABLED,
    ACTIVE,
    PAUSED,
    STOPPED,
    /** 服务端/客户端恢复后需要主人显式恢复。 */
    PAUSED_RECOVERY
}
