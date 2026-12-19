package com.dwinovo.numen.api.autonomy;

/** 一只同伴的自主模式状态。 */
public enum AutonomyMode {
    /** 未开启。 */
    OFF,
    /** 正在自主推进：新 run、续跑、课程唤醒与白名单世界动作自动同意有效。 */
    ACTIVE,
    /** 暂停自动推进：当前 run 可自然收尾，但不再自动开下一课/续跑。 */
    PAUSED,
    /** 主人停止：当前 run 已 halt，身体与研究任务取消，恢复前不推进。 */
    STOPPED,
    /** 重启、重连或崩溃恢复后需要主人显式恢复。 */
    PAUSED_RECOVERY
}
