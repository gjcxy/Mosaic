package com.xtfcg.orchestraresearch.message;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

@Slf4j
@RequiredArgsConstructor
public class WSSession implements MessageSession{

    // 消息发送模板
    private final SimpMessagingTemplate messagingTemplate;
    // 消息缓存区
    private final BlockingQueue<DialogMessageDTO> buffer = new ArrayBlockingQueue<>(1024);
    // 会话id提供者
    private final Supplier<String> sessionIdProvicer;
    // 发送消息的目标
    private final String destination;
    // 会话内消息序号：跨线程推送（并行 Agent）的总排序依据，客户端可忽略（仅防御性）
    private final AtomicLong seqCounter = new AtomicLong(0);
    // 任务执行中标记：同一会话同时只允许一个任务在执行，
    // 防两线程共享本会话队列乱序消费、双重 clean()、双 Planner 并发污染 Redis 记忆
    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * 尝试占用本会话执行新任务（CAS）。
     * @return true=占用成功（上一任务已结束）；false=会话正在执行任务，调用方应拒绝本次请求
     */
    public boolean tryStartTask() {
        return this.running.compareAndSet(false, true);
    }

    /** 任务结束释放占用（与 tryStartTask 成对使用，置于 finally） */
    public void endTask() {
        this.running.set(false);
    }

    @Override
    public String getId() {
        return this.sessionIdProvicer.get();
    }

    @Override
    public void receiveMessages(DialogMessageDTO messageDTO) {
        try {
            buffer.put(messageDTO);
        } catch (Exception e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException();
        }
    }

    @Override
    public String readMessage() {
        try {
            return buffer.take().getText();
        } catch (Exception e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    @Override
    public void sendMessage(String msg) {
        this.sendToClient(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_SERVER)
                .text(msg)
                .build());
    }

    @Override
    public void sendMessage(DialogMessageDTO messageDTO) {
        // 调用方自定义 type 原样透传（thinking/stream/result/end 等），仅空 type 回退 server 兼容旧调用方
        if (messageDTO.getType() == null) {
            messageDTO.setType(DialogMessageDTO.TYPE_SERVER);
        }
        this.sendToClient(messageDTO);
    }

    /**
     * 将消息发送给客户端
     * <p>
     * 该方法负责将一个对话消息DTO（DialogMessageDTO）发送给特定客户端它通过获取当前会话ID（sessionId），
     * 创建适当的消息头，并使用Spring的MessagingTemplate将消息实际发送到客户端如果在发送过程中发生任何异常，
     * 它将捕获并记录错误
     *
     * @param messageDTO 包含要发送给客户端的消息信息的数据传输对象
     */
    private void sendToClient(DialogMessageDTO messageDTO) {
        try {
            // 分配会话内单调递增序号
            messageDTO.setSeq(this.seqCounter.incrementAndGet());
            // 获取当前会话的ID
            String sessionId = this.sessionIdProvicer.get();

            // 创建一个下行消息头，用于发送消息到客户端
            SimpMessageHeaderAccessor downHeader = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            // 设置消息头的会话ID
            downHeader.setSessionId(sessionId);
            // 允许底层消息头被修改
            downHeader.setLeaveMutable(true);

            // 使用MessagingTemplate将消息发送到特定用户
            this.messagingTemplate.convertAndSendToUser(sessionId, destination, messageDTO, downHeader.getMessageHeaders());
        } catch (Exception e) {
            // 记录在发送消息过程中发生的异常
            log.error("Exception in sendToClient", e);
        }
    }
}
