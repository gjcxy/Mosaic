package com.xtfcg.orchestraresearch.message;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * WSSession 记忆会话标识单元测试：
 * 客户端传入合法的 conversationId 时 getId() 用它（跨 WebSocket 连接复用记忆），
 * 未传或非法时回退到连接 ID（保持老客户端行为不变）。
 */
class WSSessionConversationIdTest {

    private final WSSession session = new WSSession(mock(SimpMessagingTemplate.class), () -> "session-1", "/queue/dialog");

    @Test
    void usesClientConversationIdWhenValid() {
        session.setConversationId("conv-abc_123");
        assertThat(session.getId()).isEqualTo("conv-abc_123");
    }

    @Test
    void trimsBeforeUse() {
        session.setConversationId("  conv-1  ");
        assertThat(session.getId()).isEqualTo("conv-1");
    }

    @Test
    void fallsBackToConnectionIdWhenAbsent() {
        assertThat(session.getId()).isEqualTo("session-1");

        session.setConversationId(null);
        assertThat(session.getId()).isEqualTo("session-1");

        session.setConversationId("   ");
        assertThat(session.getId()).isEqualTo("session-1");
    }

    @Test
    void fallsBackToConnectionIdWhenInvalid() {
        // 含特殊字符
        session.setConversationId("非法 id!");
        assertThat(session.getId()).isEqualTo("session-1");

        // 超长（上限 128）
        session.setConversationId("x".repeat(129));
        assertThat(session.getId()).isEqualTo("session-1");
    }

    @Test
    void validValueAfterInvalidOneTakesEffect() {
        session.setConversationId("非法 id!");
        assertThat(session.getId()).isEqualTo("session-1");

        session.setConversationId("conv-2");
        assertThat(session.getId()).isEqualTo("conv-2");
    }
}
