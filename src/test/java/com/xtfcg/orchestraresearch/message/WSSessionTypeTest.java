package com.xtfcg.orchestraresearch.message;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * WSSession 消息协议扩展单元测试：
 * sendMessage(DTO) 不再强制覆盖 type（自定义类型原样透传，空 type 回退 server）；
 * 会话内 seq 单调递增（跨线程并行推送的总排序依据）。
 */
class WSSessionTypeTest {

    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final WSSession session = new WSSession(messagingTemplate, () -> "session-1", "/queue/dialog");

    private List<DialogMessageDTO> capturedMessages() {
        var captor = ArgumentCaptor.forClass(DialogMessageDTO.class);
        // WSSession 走带 Map 头的重载；anyMap 消除与 MessagePostProcessor 重载的歧义；
        // atLeast(1) 捕获全部实际调用（默认 verify 只匹配最后一次）
        verify(messagingTemplate, org.mockito.Mockito.atLeast(1)).convertAndSendToUser(
                org.mockito.ArgumentMatchers.eq("session-1"),
                org.mockito.ArgumentMatchers.eq("/queue/dialog"),
                captor.capture(),
                org.mockito.ArgumentMatchers.anyMap());
        return captor.getAllValues();
    }

    @Test
    void customTypePassesThroughUnchanged() {
        session.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_THINKING)
                .agent("PlannerNode")
                .step(3)
                .text("思考内容")
                .build());

        var sent = capturedMessages();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).getType()).isEqualTo(DialogMessageDTO.TYPE_THINKING);
        assertThat(sent.get(0).getAgent()).isEqualTo("PlannerNode");
        assertThat(sent.get(0).getStep()).isEqualTo(3);
        assertThat(sent.get(0).getText()).isEqualTo("思考内容");
    }

    @Test
    void nullTypeFallsBackToServer() {
        session.sendMessage(DialogMessageDTO.builder().text("旧调用方").build());

        var sent = capturedMessages();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).getType()).isEqualTo(DialogMessageDTO.TYPE_SERVER);
    }

    @Test
    void seqIsMonotonicAcrossMessages() {
        session.sendMessage(DialogMessageDTO.builder().type(DialogMessageDTO.TYPE_STATUS).text("a").build());
        session.sendMessage(DialogMessageDTO.builder().type(DialogMessageDTO.TYPE_STREAM).text("b").build());
        session.sendMessage(DialogMessageDTO.builder().type(DialogMessageDTO.TYPE_END).text("c").build());

        var sent = capturedMessages();
        assertThat(sent).extracting(DialogMessageDTO::getSeq).containsExactly(1L, 2L, 3L);
    }
}
