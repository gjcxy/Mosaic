package com.xtfcg.orchestraresearch.message;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;

public interface MessageSession {

    /**
     * 记忆会话标识（用作 Redis 记忆键）。
     * 客户端传入 conversationId 时用它（跨 WebSocket 连接复用），未传入或非法时回退到连接 ID；
     * 无会话上下文的实现（如单元测试替身）默认返回 null，调用方按无记忆处理。
     *
     * @return 会话 ID，无则返回 null
     */
    default String getId() {
        return null;
    }

    /**
     * 设置客户端传入的记忆会话标识（由入口在任务开始前调用）。
     * 默认空实现：无记忆能力的实现（如单元测试替身）无需关心。
     *
     * @param conversationId 客户端生成的会话标识，不传/非法时由实现方回退到连接 ID
     */
    default void setConversationId(String conversationId) {
    }

    /**
     * 可选用户标识（用于 GLOBAL 偏好归属）；无用户概念的实现返回 null。
     */
    default String getUserId() {
        return null;
    }

    /**
     * 设置客户端传入的用户标识；默认空实现。
     *
     * @param userId 客户端用户标识，不传/非法时由实现方按未传处理
     */
    default void setUserId(String userId) {
    }

    /**
     * 接收消息
     * @param messageDTO
     */
    void receiveMessages(DialogMessageDTO messageDTO);

    /**
     * 读取消息
     * @return
     */
    String readMessage();

    /**
     * 发生消息
     * @param msg
     */
    void sendMessage(String msg);

    /**
     * 发送消息
     * @param messageDTO
     */
    void sendMessage(DialogMessageDTO messageDTO);

    /**
     * 尝试占用本会话执行新任务（CAS 并发守卫）。
     * 默认放行（测试替身等无并发场景的实现无需关心）；
     * 真实会话（{@link WSSession}）在上一任务未结束时返回 false，调用方应拒绝本次请求。
     *
     * @return true=占用成功；false=会话正在执行任务
     */
    default boolean tryStartTask() {
        return true;
    }

    /**
     * 任务结束释放占用（与 {@link #tryStartTask()} 成对使用，置于 finally）。
     */
    default void endTask() {
    }

    /**
     * 会话是否收到取消请求（协作式取消标记）。
     * <p>
     * Agent 循环/流式订阅在各边界轮询该标记，置位后尽快停止并抛出
     * {@link com.xtfcg.orchestraresearch.agent.TaskCancelledException} 收尾。
     * 默认返回 false：无并发取消场景的实现（测试替身等）无需关心。
     *
     * @return true=已收到取消请求，应停止当前任务
     */
    default boolean isCancelled() {
        return false;
    }
}
