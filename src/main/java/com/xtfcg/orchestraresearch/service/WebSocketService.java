package com.xtfcg.orchestraresearch.service;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;

public interface WebSocketService {

    /**
     * 对话处理
     *
     * @param message        消息数据
     * @param headerAccessor 消息头
     */
    void enhancedDialog(DialogMessageDTO message, SimpMessageHeaderAccessor headerAccessor);

    /**
     * 取消处理：请求停止当前会话正在执行的任务（协作式取消，复用 status 消息回推结果）
     *
     * @param headerAccessor 消息头
     */
    void cancelDialog(SimpMessageHeaderAccessor headerAccessor);

}
