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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 复审任务上下文同时含旧/新报告 ID 时，必须读取最新文件，而不是第一个出现的旧 ID。
 */
class ReviewerNodeUuidTest {

    private static final String OLD_UUID = "17f38bc49d9449f69fcc031b5527302d";
    private static final String NEW_UUID = "2189c3bd5df14b54be2a2f87a23d7a59";
    private static final String INCOMPLETE_HTML =
            "<html><body><h1>研究报告</h1><p>只有开头，没有结论、建议。</p></body>";

    static class CapturingSession implements MessageSession {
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
        }
    }

    @Test
    void extractUuidPrefersLatestReportIdOverOldContext() {
        var text = "预览链接:http://localhost:8090/content/open/" + OLD_UUID
                + ",resultStep:0]->[reviewerAgent,Task:对已保存报告进行审核。报告文件ID：" + OLD_UUID
                + "；预览链接：http://localhost:8090/content/open/" + OLD_UUID
                + "\n# 上个子任务执行结果\n…"
                + "->[reviewerAgent,Task:对第1次返修后的最新报告进行复审。最新报告文件ID：" + NEW_UUID
                + "；预览链接：http://localhost:8090/content/open/" + NEW_UUID;

        assertThat(ReviewerNode.extractUuid(text)).isEqualTo(NEW_UUID);
    }

    @Test
    void extractUuidFallsBackToLastReportIdWithoutLatestMarker() {
        var text = "报告文件ID：" + OLD_UUID + " -> 修订后 报告文件ID：" + NEW_UUID;

        assertThat(ReviewerNode.extractUuid(text)).isEqualTo(NEW_UUID);
    }

    @Test
    void reviewerReadsLatestReportWhenContextContainsOldId() {
        var fileStorageService = mock(FileStorageService.class);
        when(fileStorageService.getFileBytes(NEW_UUID))
                .thenReturn(INCOMPLETE_HTML.getBytes(StandardCharsets.UTF_8));
        var props = new ReportProperties();
        props.setMinChars(10);

        var reviewer = new ReviewerNode(new CapturingSession());
        ReflectionTestUtils.setField(reviewer, "fileStorageService", fileStorageService);
        ReflectionTestUtils.setField(reviewer, "completenessChecker",
                new ReportCompletenessChecker(props));
        ReflectionTestUtils.setField(reviewer, "planChatClient", mock(ChatClient.class));

        var task = "预览链接:http://localhost:8090/content/open/" + OLD_UUID
                + ",resultStep:0]->[reviewerAgent,Task:对已保存报告进行审核。报告文件ID：" + OLD_UUID
                + "；预览链接：http://localhost:8090/content/open/" + OLD_UUID
                + "\n# 上个子任务执行结果\n…"
                + "->[reviewerAgent,Task:对第1次返修后的最新报告进行复审。最新报告文件ID：" + NEW_UUID
                + "；预览链接：http://localhost:8090/content/open/" + NEW_UUID;

        reviewer.solveTask(task);

        verify(fileStorageService).getFileBytes(NEW_UUID);
        verify(fileStorageService, never()).getFileBytes(OLD_UUID);
    }
}
