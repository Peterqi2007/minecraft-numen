package com.dwinovo.numen.api.client.agent;

import com.dwinovo.numen.api.network.NumenNetwork;
import com.dwinovo.numen.api.network.payload.CourseAdminPayload;
import com.dwinovo.numen.api.network.payload.CourseAdminResultPayload;
import com.dwinovo.numen.api.network.payload.AutonomousActionPayload;
import com.google.gson.JsonObject;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** 主人客户端上主题/课程 UI 的请求入口与答复分发。 */
public final class ClientCourse {

    private static final AtomicLong IDS = new AtomicLong();
    private static final Map<Long, Consumer<CourseAdminResultPayload>> PENDING = new ConcurrentHashMap<>();

    private ClientCourse() {}

    public static long request(UUID companion, String op, JsonObject body, Consumer<CourseAdminResultPayload> done) {
        long id = IDS.incrementAndGet();
        if (done != null) {
            PENDING.put(id, done);
        }
        NumenNetwork.sendToServer(new CourseAdminPayload(companion, op, body == null ? "" : body.toString(), id));
        return id;
    }

    /** ClientPayloadHandlers 安装的答复处理（客户端主线程）。 */
    public static void received(CourseAdminResultPayload p) {
        Consumer<CourseAdminResultPayload> done = PENDING.remove(p.requestId());
        if (done != null) {
            done.accept(p);
        }
    }

    /** 主人 UI 发起自主模式动作（on/off/pause/resume/stop）；服务端校验主人身份后执行并推状态。 */
    public static void autonomous(UUID companion, String action) {
        NumenNetwork.sendToServer(new AutonomousActionPayload(companion, action));
    }
}
