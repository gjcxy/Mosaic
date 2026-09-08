package com.xtfcg.orchestraresearch.controller;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.service.WebSocketService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Slf4j
public class WebSocketController {

    private final WebSocketService webSocketService;

    /**
     * 处理发送到 "/enhanced-dialog" 路径的消息。
     *
     * @param message 接收到的消息内容，封装为 `DialogMessageDTO` 对象
     * @param headerAccessor 提供对消息头部的访问，用于获取会话相关信息
     */
    @MessageMapping("/enhanced-dialog")
    public void enhancedDialog(@Payload DialogMessageDTO message, SimpMessageHeaderAccessor headerAccessor){
        log.info("enhanced-dialog: {}", message);
        this.webSocketService.enhancedDialog(message, headerAccessor);
    }

    /**
     * 处理发送到 "/enhanced-cancel" 路径的消息：请求停止当前会话正在执行的任务。
     * 客户端在任务运行中发送空 body 即可（对应前端"停止"按钮）。
     *
     * @param headerAccessor 提供对消息头的访问，用于获取会话相关信息
     */
    @MessageMapping("/enhanced-cancel")
    public void cancelDialog(SimpMessageHeaderAccessor headerAccessor){
        this.webSocketService.cancelDialog(headerAccessor);
    }
}
