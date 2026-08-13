package com.xtfcg.orchestraresearch.message;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;

public interface MessageSession {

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
