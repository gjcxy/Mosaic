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
import java.util.regex.Pattern;

@Slf4j
@RequiredArgsConstructor
public class WSSession implements MessageSession{

    /** 合法的记忆会话标识：字母/数字/下划线/连字符，长度 1~128（客户端生成，会拼进 Redis 键名） */
    private static final Pattern VALID_CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");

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
    // 取消请求标记：cancel() 置位（仅任务在跑时受理），endTask() 随 running 一并复位。
    // 协作式取消——Agent 循环/流式订阅轮询 isCancelled() 后主动停止，不中断工作线程
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    // 记忆会话标识（客户端传入、跨连接复用）：非空时 getId() 用它，否则回退连接 ID
    private volatile String conversationId;
    // 客户端可选用户标识（GLOBAL 偏好归属）：非法/空值按未传处理
    private volatile String userId;

    /**
     * 尝试占用本会话执行新任务（CAS）。
     * @return true=占用成功（上一任务已结束）；false=会话正在执行任务，调用方应拒绝本次请求
     */
    public boolean tryStartTask() {
        return this.running.compareAndSet(false, true);
    }

    /**
     * 请求取消当前任务（协作式取消：置位取消标记，由任务方在边界轮询停止）。
     * 仅当任务在跑时受理——空闲会话与上一任务刚结束（endTask 已复位）的竞态窗口
     * 均返回 false，避免误取消新任务。
     *
     * @return true=受理（任务在跑中，将尽快停止）；false=当前无任务可取消
     */
    public boolean cancel() {
        if (this.running.get()) {
            this.cancelled.set(true);
            return true;
        }
        return false;
    }

    @Override
    public boolean isCancelled() {
        return this.cancelled.get();
    }

    /** 任务结束释放占用（与 tryStartTask 成对使用，置于 finally）；取消标记随任务一并复位 */
    public void endTask() {
        this.running.set(false);
        this.cancelled.set(false);
    }

    @Override
    public void setConversationId(String conversationId) {
        var candidate = conversationId == null ? null : conversationId.trim();
        if (candidate == null || candidate.isEmpty()) {
            this.conversationId = null;
            return;
        }
        if (!VALID_CONVERSATION_ID.matcher(candidate).matches()) {
            // 非法标识（超长/含特殊字符）退回连接 ID：不让客户端输入直接决定 Redis 键名
            log.warn("会话 {} 收到非法的 conversationId（长度 {}），回退使用连接 ID",
                    this.sessionIdProvicer.get(), candidate.length());
            this.conversationId = null;
            return;
        }
        this.conversationId = candidate;
    }

    @Override
    public void setUserId(String userId) {
        var candidate = userId == null ? null : userId.trim();
        if (candidate == null || candidate.isEmpty()) {
            this.userId = null;
            return;
        }
        if (!VALID_CONVERSATION_ID.matcher(candidate).matches()) {
            log.warn("会话 {} 收到非法的 userId（长度 {}），按未传处理",
                    this.sessionIdProvicer.get(), candidate.length());
            this.userId = null;
            return;
        }
        this.userId = candidate;
    }

    @Override
    public String getUserId() {
        return this.userId;
    }

    @Override
    public String getId() {
        // 客户端传入的标识优先（跨连接复用记忆）；未传或非法时回退连接 ID（原行为）
        return this.conversationId != null ? this.conversationId : this.sessionIdProvicer.get();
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
