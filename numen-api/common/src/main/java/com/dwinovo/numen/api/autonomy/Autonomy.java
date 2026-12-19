package com.dwinovo.numen.api.autonomy;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 自主模式的服务端运行状态（单一事实来源的低层访问）。
 *
 * <p>正式落盘与命令校验在 {@code AutonomousService} 里；这里只保存进程内当前模式，供 ConsentDesk、
 * 课程协调器等权威点读取，避免它们各自猜。服务器停止时清空；loaded 状态会在启动恢复时重新灌入。
 */
public final class Autonomy {

    private static final Map<UUID, AutonomyMode> MODES = new ConcurrentHashMap<>();

    private Autonomy() {}

    public static AutonomyMode mode(UUID companion) {
        return MODES.getOrDefault(companion, AutonomyMode.OFF);
    }

    public static boolean active(UUID companion) {
        return mode(companion) == AutonomyMode.ACTIVE;
    }

    public static void setMode(UUID companion, AutonomyMode mode) {
        MODES.put(companion, mode == null ? AutonomyMode.OFF : mode);
    }

    public static void forget(UUID companion) {
        MODES.remove(companion);
    }

    /** 服务器停止/测试复位。 */
    public static void clear() {
        MODES.clear();
    }
}
