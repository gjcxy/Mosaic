package com.xtfcg.orchestraresearch.message;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class WSSessionManagement {

    // 基本的消息发送模板
    public final SimpMessagingTemplate messagingTemplate;

    // 定义会话对象，用来存储会话消息，key为会话ID，value为会话对象
    private final Map<String,MessageSession> sessionMap = new ConcurrentHashMap<>();

    /**
     * 通过会话id获取会话对象
     */
    public MessageSession sessionDialog(String sessionId) {
        return sessionMap.computeIfAbsent(sessionId, k -> new WSSession(this.messagingTemplate, () -> k, "/queue/dialog"));
    }

    /**
     * 清理会话对象
     */
    public void clean(String sessionId) {
        this.sessionMap.remove(sessionId);
    }

    /**
     * 会话是否已建立（直查不新建）。与 {@link #sessionDialog(String)} 的 computeIfAbsent 语义区分：
     * 用于无任务回执等"不应拉活会话"的场景。
     */
    public boolean sessionExists(String sessionId) {
        return this.sessionMap.containsKey(sessionId);
    }

    /**
     * 请求取消某会话正在执行的任务（由取消入站消息触发）。
     * <p>
     * 与 {@link #sessionDialog(String)} 不同：直查不新建——未知会话（无任务/已被 clean）返回 false，
     * 避免取消请求把不存在的会话拉活。
     *
     * @param sessionId WebSocket 会话 ID
     * @return true=受理（任务在跑，将尽快停止）；false=会话不存在或当前无任务在跑
     */
    public boolean cancelTask(String sessionId) {
        var session = this.sessionMap.get(sessionId);
        return session instanceof WSSession ws && ws.cancel();
    }

    /**
     * 连接断开：若该会话仍有任务在跑，请求取消。
     * 客户端已经不在了，任务跑完也没人接收结果，继续跑只是烧 token；
     * 会话对象不在这里清理——任务收尾的 finally 会清理（见 WebSocketServiceImpl）。
     */
    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        var sessionId = event.getSessionId();
        if (this.cancelTask(sessionId)) {
            log.info("连接断开，已请求取消会话 {} 上运行中的任务", sessionId);
        }
    }
}
