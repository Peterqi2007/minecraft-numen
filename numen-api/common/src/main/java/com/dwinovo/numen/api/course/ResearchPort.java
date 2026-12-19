package com.dwinovo.numen.api.course;

import java.util.function.Consumer;

/**
 * 主人客户端上的联网研究能力（只读、有界）。只有内置 Research 工具经它发起研究；
 * 服务端与插件不持有 provider 密钥。
 */
public interface ResearchPort {

    /** 是否已配置可用的搜索 provider 与密钥。 */
    boolean available();

    /**
     * 有界执行一次“搜索—阅读—再搜索”。成功时 {@code summary} 不超过 300 字；
     * 无 provider、认证/配额失败、超时、证据不足或 brief 校验失败都标记 {@code runtimeFailure=true}。
     */
    void research(String focus, Consumer<Result> done);

    record Result(boolean ok, boolean runtimeFailure, String summary, String detail) {
        public static Result success(String summary) {
            return new Result(true, false, summary, "");
        }

        public static Result runtimeFailure(String message) {
            return new Result(false, true, "", message);
        }

        public static Result ordinaryFailure(String message) {
            return new Result(false, false, "", message);
        }
    }
}
