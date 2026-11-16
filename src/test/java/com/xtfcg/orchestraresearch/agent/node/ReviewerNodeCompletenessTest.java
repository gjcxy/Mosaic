package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.review.ReportCompletenessChecker;
import com.xtfcg.orchestraresearch.agent.review.ReportProperties;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 审核前置完整性检查：报告截断/缺章时直接判 passed=false，不调用 LLM 审核。
 */
class ReviewerNodeCompletenessTest {

    private static final String UUID = "0123456789abcdef0123456789abcdef";
    private static final String INCOMPLETE_HTML =
            "<html><body><h1>研究报告</h1><p>只有开头，没有结论、建议。</p></body>";

    static class CapturingSession implements MessageSession {
        final List<DialogMessageDTO> sent = new ArrayList<>();

        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return null;
        }

        @Override
        public void sendMessage(String msg) {
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
            sent.add(messageDTO);
        }
    }

    @Test
    void incompleteReportReturnsFailedWithoutCallingLlm() {
        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(UUID))
                .thenReturn(INCOMPLETE_HTML.getBytes(StandardCharsets.UTF_8));
        var planChatClient = mock(ChatClient.class);

        var props = new ReportProperties();
        props.setMinChars(10);
        var reviewer = new ReviewerNode(new CapturingSession());
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);
        ReflectionTestUtils.setField(reviewer, "completenessChecker",
                new ReportCompletenessChecker(props));
        ReflectionTestUtils.setField(reviewer, "planChatClient", planChatClient);

        var result = reviewer.solveTask("审核报告\n报告文件ID:" + UUID);

        assertThat(result).contains("\"passed\":false").contains("报告完整性检查未通过");
        assertThat(reviewer.isFailed()).isFalse();
        verifyNoInteractions(planChatClient);
    }
}
