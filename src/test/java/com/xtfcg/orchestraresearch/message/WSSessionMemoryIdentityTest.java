package com.xtfcg.orchestraresearch.message;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WSSessionMemoryIdentityTest {

    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final WSSession session = new WSSession(messagingTemplate, () -> "session-1", "/queue/dialog");

    @Test
    void validUserIdIsKept() {
        session.setUserId("user-1");
        assertThat(session.getUserId()).isEqualTo("user-1");
    }

    @Test
    void blankOrInvalidUserIdFallsBackToNull() {
        session.setUserId("user-1");
        session.setUserId(" ");
        assertThat(session.getUserId()).isNull();

        session.setUserId("bad id!");
        assertThat(session.getUserId()).isNull();
    }

    @Test
    void conversationIdAndUserIdAreIndependent() {
        session.setConversationId("conv-1");
        session.setUserId("user-1");

        assertThat(session.getId()).isEqualTo("conv-1");
        assertThat(session.getUserId()).isEqualTo("user-1");
    }
}
