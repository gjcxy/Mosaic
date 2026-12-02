package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.agent.review.EvidenceTableNormalizer;
import com.xtfcg.orchestraresearch.agent.review.EvidenceTableValidator;
import com.xtfcg.orchestraresearch.agent.review.ReportCompletenessChecker;
import com.xtfcg.orchestraresearch.agent.review.ReportProperties;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Writer 落盘前契约门禁：返修任务要求保留证据强度列时，
 * 新报告缺列或同源标「强」不得保存。
 */
class WriterNodeContractGateTest {

    private static final String PREVIOUS_ID = "df58727edb11497f979220ba92586894";

    private static final String PREVIOUS_WITH_COLUMN = """
            <html><body>
            <h2>研究背景</h2><p>背景</p>
            <h2>核心结论</h2><p>结论</p>
            <h2>关键发现</h2><p>发现</p>
            <h2>不足与风险</h2><p>风险</p>
            <h2>建议</h2><p>建议</p>
            <table>
              <tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>
              <tr><td>85%</td><td>掘金</td><td>否</td><td>弱</td></tr>
            </table>
            </body></html>
            """;

    private static final String NEW_WITHOUT_COLUMN = """
            <html><body>
            <h2>研究背景</h2><p>背景</p>
            <h2>核心结论</h2><p>结论</p>
            <h2>关键发现</h2><p>发现</p>
            <h2>不足与风险</h2><p>风险</p>
            <h2>建议</h2><p>建议</p>
            <table>
              <tr><th>数据项</th><th>原始来源</th><th>备注</th></tr>
              <tr><td>岗位翻倍</td><td>智联招聘</td><td>标注为“强”</td></tr>
            </table>
            </body></html>
            """;

    private static final String BODY_CLAIMS_STRONG = """
            <html><body>
            <h2>研究背景</h2><p>背景</p>
            <h2>核心结论</h2><p>结论</p>
            <h2>关键发现</h2><p>该数据来自独立第三方机构，具备强信源支持。</p>
            <h2>不足与风险</h2><p>风险</p>
            <h2>建议</h2><p>建议</p>
            <table>
              <tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>
              <tr><td>85%</td><td>掘金</td><td>否</td><td>弱</td></tr>
            </table>
            </body></html>
            """;

    private static final String BODY_CLAIMS_STRONG_ROW = """
            <html><body>
            <h2>研究背景</h2><p>背景</p>
            <h2>核心结论</h2><p>结论</p>
            <h2>关键发现</h2><p>该数据来自独立第三方机构，具备强信源支持。</p>
            <h2>不足与风险</h2><p>风险</p>
            <h2>建议</h2><p>建议</p>
            <table>
              <tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th><th>备注</th></tr>
              <tr><td>85%</td><td>掘金</td><td>否</td><td>强</td><td>单一来源</td></tr>
            </table>
            </body></html>
            """;

    @Test
    void bodyClaimingStrongSupportIsNormalizedAndSaved() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(BODY_CLAIMS_STRONG, "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.saveFile(any(byte[].class))).thenReturn("new-report-id");
        when(storage.generateOpenUrl("new-report-id"))
                .thenReturn("http://localhost:8090/content/open/new-report-id");

        var writer = writer(model, storage);
        var result = writer.solveTask("返修报告");

        var captor = ArgumentCaptor.forClass(byte[].class);
        verify(storage).saveFile(captor.capture());
        var saved = new String(captor.getValue(), StandardCharsets.UTF_8);
        assertThat(saved).doesNotContain("强信源支持").contains("证据等级见证据表");
        assertThat(result).contains("new-report-id");
    }

    @Test
    void strongSingleSourceRowIsDowngradedAndSaved() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(BODY_CLAIMS_STRONG_ROW, "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.saveFile(any(byte[].class))).thenReturn("new-report-id");
        when(storage.generateOpenUrl("new-report-id"))
                .thenReturn("http://localhost:8090/content/open/new-report-id");

        var writer = writer(model, storage);
        var result = writer.solveTask("返修报告");

        var captor = ArgumentCaptor.forClass(byte[].class);
        verify(storage).saveFile(captor.capture());
        var saved = new String(captor.getValue(), StandardCharsets.UTF_8);
        assertThat(saved).contains("<td>中</td>")
                .doesNotContain("<td>强</td>")
                .doesNotContain("强信源支持");
        assertThat(result).contains("new-report-id");
    }

    @Test
    void revisionDroppingEvidenceColumnFailsBeforeSave() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(NEW_WITHOUT_COLUMN, "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.getFileBytes(PREVIOUS_ID))
                .thenReturn(PREVIOUS_WITH_COLUMN.getBytes(StandardCharsets.UTF_8));

        var writer = writer(model, storage);
        var result = writer.solveTask("第2轮返修：已达标项（证据强度列）不得回退。文件ID:" + PREVIOUS_ID);

        assertThat(result).contains("报告契约校验失败").contains("证据强度");
        verify(storage, never()).saveFile(any(byte[].class));
    }

    @Test
    void compliantReportWithColumnIsSaved() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(PREVIOUS_WITH_COLUMN, "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.getFileBytes(PREVIOUS_ID))
                .thenReturn(PREVIOUS_WITH_COLUMN.getBytes(StandardCharsets.UTF_8));
        when(storage.saveFile(any(byte[].class))).thenReturn("new-report-id");
        when(storage.generateOpenUrl("new-report-id"))
                .thenReturn("http://localhost:8090/content/open/new-report-id");

        var writer = writer(model, storage);
        var result = writer.solveTask("第2轮返修：已达标项（证据强度列）不得回退。文件ID:" + PREVIOUS_ID);

        verify(storage).saveFile(any(byte[].class));
        assertThat(result).contains("new-report-id");
    }

    @Test
    void structuredMustKeepEvidenceTableIsEnforced() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(NEW_WITHOUT_COLUMN, "stop"));
        var storage = mock(FileStorageService.class);

        var writer = writer(model, storage);
        var result = writer.solveTask("第2轮返修\nREVISION_ITEMS:\n"
                + "[{\"id\":\"R1\",\"type\":\"must_keep\",\"target\":\"evidence_table\","
                + "\"instruction\":\"保留独立列\"}]");

        assertThat(result).contains("报告契约校验失败").contains("证据强度");
        verify(storage, never()).saveFile(any(byte[].class));
    }

    @Test
    void structuredMustKeepSourceLinksIsEnforced() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(PREVIOUS_WITH_COLUMN, "stop"));
        var storage = mock(FileStorageService.class);

        var writer = writer(model, storage);
        var result = writer.solveTask("第2轮返修\nREVISION_ITEMS:\n"
                + "[{\"id\":\"R2\",\"type\":\"must_keep\",\"target\":\"source_links\","
                + "\"instruction\":\"保留可点击链接\"}]");

        assertThat(result).contains("报告契约校验失败").contains("来源链接");
        verify(storage, never()).saveFile(any(byte[].class));
    }

    private static WriterNode writer(ChatModel model, FileStorageService storage) {
        var writer = new WriterNode(mock(MessageSession.class));
        ReflectionTestUtils.setField(writer, "chatClient", ChatClient.builder(model).build());
        ReflectionTestUtils.setField(writer, "promptManagement", prompts());
        ReflectionTestUtils.setField(writer, "fileStorageService", storage);
        ReflectionTestUtils.setField(writer, "sectionedEnabled", false);
        ReflectionTestUtils.setField(writer, "completenessChecker",
                new ReportCompletenessChecker(props()));
        ReflectionTestUtils.setField(writer, "evidenceTableValidator", new EvidenceTableValidator());
        ReflectionTestUtils.setField(writer, "evidenceTableNormalizer", new EvidenceTableNormalizer());
        var cfg = new ModelConfig.BaseModelConfig();
        cfg.setStream(false);
        ReflectionTestUtils.setField(writer, "modelConfig", cfg);
        return writer;
    }

    private static ReportProperties props() {
        var props = new ReportProperties();
        props.setMinChars(0);
        return props;
    }

    private static PromptManagement prompts() {
        var prompts = mock(PromptManagement.class);
        when(prompts.getPrompt(Constant.Prompts.REPORT_WRITER_SYSTEM)).thenReturn("writer-system");
        when(prompts.getPrompt(Constant.Prompts.FINAL_REPORT_GENERATOR)).thenReturn("writer-user {task}");
        return prompts;
    }

    private static ChatResponse response(String text, String finishReason) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text),
                        ChatGenerationMetadata.builder().finishReason(finishReason).build())))
                .build();
    }
}
