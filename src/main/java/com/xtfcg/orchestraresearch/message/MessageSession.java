package com.xtfcg.orchestraresearch.message;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;

public interface MessageSession {

    /**
     * 会话 ID（WebSocket sessionId，用作对话记忆的 conversationId）。
     * 无会话上下文的实现（如单元测试替身）默认返回 null，调用方按无记忆处理。
     *
     * @return 会话 ID，无则返回 null
     */
    default String getId() {
        return null;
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
}
