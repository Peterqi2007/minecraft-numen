package com.dwinovo.numen.api.agent.loop;

/**
 * 自主模式的 owner guidance 旁路端口（只由主人面板输入产生）。
 *
 * <p>它不是收件箱条目：不经过 {@code SerialCalls.arrived}，不唤醒空闲循环，也不解开停牌。
 * 内核只在已经开始的 run 的下一个模型边界问它取一次；真正写进并随模型请求发出之后才通知
 * {@link #delivered(String)}。收尾态由 {@link #blocked()} 拒绝取用。
 *
 * <p>队列容量、合并、身份绑定、暂停/停牌与生命周期由实现方（课程/自主模式协调器）管理。
 */
public interface GuidancePort {

    /** 没有 guidance 时的实现。 */
    GuidancePort NONE = new GuidancePort() {
        @Override
        public String take() {
            return "";
        }

        @Override
        public void delivered(String text) {
        }
    };

    /**
     * 取一批此刻可以注入的 guidance（已合并、已按配置校验）；没有返回空串。
     * 只在当前有 run 且未处于收尾态时被调用；取出的内容若最终没有进入模型请求，不得算送达。
     */
    String take();

    /** 这批 guidance 已经实际写入并随模型请求发出。 */
    void delivered(String text);

    /** 当前课程单元正在收尾：不取、不接收新的 guidance。 */
    default boolean blocked() {
        return false;
    }
}
