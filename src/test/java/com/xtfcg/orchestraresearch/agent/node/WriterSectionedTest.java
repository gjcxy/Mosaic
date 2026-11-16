package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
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
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Writer 分章节生成：大纲一次 + 每章一次，最后拼进统一 HTML 模板。
 * 任一章截断/大纲失败时不落盘，整体按失败处理。
 */
class WriterSectionedTest {

    private static final String OUTLINE_JSON = """
            {"title":"测试报告","sections":[
              {"heading":"研究背景","focus":"背景与目标"},
              {"heading":"核心结论","focus":"关键结论"}
            ]}
            """;
    private static final String SHELL = """
            <!DOCTYPE html><html><head><title><!--REPORT_TITLE--></title></head>
            <body><!--REPORT_CONTENT--></body></html>
            """;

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

    private static ChatResponse response(String text, String finishReason) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text),
                        ChatGenerationMetadata.builder().finishReason(finishReason).build())))
                .build();
    }

    private static PromptManagement prompts() {
        var prompts = mock(PromptManagement.class);
        when(prompts.getPrompt(Constant.Prompts.REPORT_WRITER_OUTLINE_SYSTEM)).thenReturn("outline-system");
        when(prompts.getPrompt(Constant.Prompts.REPORT_WRITER_OUTLINE_USER_TASK))
                .thenReturn("outline-user {task}");
        when(prompts.getPrompt(Constant.Prompts.REPORT_WRITER_SECTION_SYSTEM)).thenReturn("section-system");
        when(prompts.getPrompt(Constant.Prompts.REPORT_WRITER_SECTION_USER_TASK))
                .thenReturn("section-user {title} {outline} {heading} {focus} {task}");
        when(prompts.getPrompt(Constant.Prompts.REPORT_SHELL)).thenReturn(SHELL);
        when(prompts.getPrompt(Constant.Prompts.REPORT_WRITER_SYSTEM)).thenReturn("writer-system");
        when(prompts.getPrompt(Constant.Prompts.FINAL_REPORT_GENERATOR)).thenReturn("writer-user {task}");
        return prompts;
    }

    private static WriterNode writer(ChatModel model, boolean stream, boolean sectioned,
                                     PromptManagement prompts, FileStorageService storage) {
        var writer = new WriterNode(new CapturingSession());
        ReflectionTestUtils.setField(writer, "chatClient", ChatClient.builder(model).build());
        ReflectionTestUtils.setField(writer, "promptManagement", prompts);
        ReflectionTestUtils.setField(writer, "fileStorageService", storage);
        ReflectionTestUtils.setField(writer, "sectionedEnabled", sectioned);
        ReflectionTestUtils.setField(writer, "maxSections", 8);
        var cfg = new ModelConfig.BaseModelConfig();
        cfg.setStream(stream);
        ReflectionTestUtils.setField(writer, "modelConfig", cfg);
        return writer;
    }

    @Test
    void sectionedReportAssemblesAllChapters() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(
                response(OUTLINE_JSON, "stop"),
                response("<h2>研究背景</h2><p>背景内容</p>", "stop"),
                response("<h2>核心结论</h2><p>结论内容</p>", "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.saveFile(any(byte[].class))).thenReturn("uuid123");
        when(storage.generateOpenUrl("uuid123")).thenReturn("http://localhost/content/open/uuid123");

        var writer = writer(model, false, true, prompts(), storage);
        var result = writer.solveTask("研究任务");

        assertThat(result).contains("报告文件ID:uuid123");
        var captor = ArgumentCaptor.forClass(byte[].class);
        verify(storage).saveFile(captor.capture());
        var html = new String(captor.getValue(), StandardCharsets.UTF_8);
        assertThat(html).contains("测试报告", "研究背景", "背景内容", "核心结论", "结论内容", "</html>")
                .doesNotContain("<!--REPORT_CONTENT-->");
        verify(model, times(3)).call(any(Prompt.class));
    }

    @Test
    void truncatedChapterFailsWithoutSaving() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(
                response(OUTLINE_JSON, "stop"),
                response("<h2>研究背景</h2><p>写到一半", "length"));
        var storage = mock(FileStorageService.class);

        var writer = writer(model, false, true, prompts(), storage);
        var result = writer.solveTask("研究任务");

        assertThat(writer.isFailed()).isTrue();
        assertThat(result).contains("max_tokens");
        verify(storage, never()).saveFile(any(byte[].class));
    }

    @Test
    void invalidOutlineFailsWithoutSaving() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response("不是 JSON", "stop"));
        var storage = mock(FileStorageService.class);

        var writer = writer(model, false, true, prompts(), storage);
        var result = writer.solveTask("研究任务");

        assertThat(writer.isFailed()).isTrue();
        assertThat(result).contains("大纲");
        verify(storage, never()).saveFile(any(byte[].class));
    }

    @Test
    void sectionedDisabledKeepsSingleCall() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(
                response("<html><body>单次报告</body></html>", "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.saveFile(any(byte[].class))).thenReturn("uuid456");
        when(storage.generateOpenUrl("uuid456")).thenReturn("http://localhost/content/open/uuid456");

        var writer = writer(model, false, false, prompts(), storage);
        writer.solveTask("研究任务");

        verify(model, times(1)).call(any(Prompt.class));
    }

    @Test
    void streamingChaptersShareOneStreamId() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(OUTLINE_JSON, "stop"));
        when(model.stream(any(Prompt.class))).thenReturn(
                Flux.just(response("<h2>研究背景</h2><p>背景内容</p>", "stop")),
                Flux.just(response("<h2>核心结论</h2><p>结论内容</p>", "stop")));
        var storage = mock(FileStorageService.class);
        when(storage.saveFile(any(byte[].class))).thenReturn("uuid789");
        when(storage.generateOpenUrl("uuid789")).thenReturn("http://localhost/content/open/uuid789");
        var session = new CapturingSession();

        var writer = new WriterNode(session);
        ReflectionTestUtils.setField(writer, "chatClient", ChatClient.builder(model).build());
        ReflectionTestUtils.setField(writer, "promptManagement", prompts());
        ReflectionTestUtils.setField(writer, "fileStorageService", storage);
        ReflectionTestUtils.setField(writer, "sectionedEnabled", true);
        ReflectionTestUtils.setField(writer, "maxSections", 8);
        var cfg = new ModelConfig.BaseModelConfig();
        cfg.setStream(true);
        ReflectionTestUtils.setField(writer, "modelConfig", cfg);

        writer.solveTask("研究任务");

        var streams = session.sent.stream()
                .filter(dto -> DialogMessageDTO.TYPE_STREAM.equals(dto.getType()))
                .toList();
        assertThat(streams).isNotEmpty();
        assertThat(streams).extracting(DialogMessageDTO::getStreamId)
                .containsOnly(streams.get(0).getStreamId());
        assertThat(String.join("", streams.stream().map(DialogMessageDTO::getText).toList()))
                .contains("研究背景", "核心结论");
        assertThat(session.sent)
                .filteredOn(dto -> DialogMessageDTO.TYPE_RESULT.equals(dto.getType()))
                .extracting(DialogMessageDTO::getStreamId)
                .containsOnly(streams.get(0).getStreamId());
    }
}
