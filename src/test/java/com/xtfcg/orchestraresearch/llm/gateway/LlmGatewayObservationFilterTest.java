package com.xtfcg.orchestraresearch.llm.gateway;

import io.micrometer.observation.Observation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LlmGatewayObservationFilterTest {

    @AfterEach
    void clear() {
        LlmCallContextHolder.clear();
    }

    @Test
    void writesSessionAndGatewayAttributes() {
        LlmCallContextHolder.update(ctx -> ctx.withSession("conv-1", "user-1")
                .withTask("task-1", "PlannerNode")
                .withAttempt("plan-agent", "primary", 2, 6, 1, "CLOSED", "streaming")
                .withFailure(LlmErrorKind.RATE_LIMIT, 6));
        var context = new Observation.Context();

        new LlmGatewayObservationFilter().map(context);

        assertThat(value(context, "langfuse.session.id")).isEqualTo("conv-1");
        assertThat(value(context, "langfuse.user.id")).isEqualTo("user-1");
        assertThat(value(context, "langfuse.trace.name")).isEqualTo("research-task");
        assertThat(value(context, "llm.gateway.task_id")).isEqualTo("task-1");
        assertThat(value(context, "llm.gateway.role")).isEqualTo("plan-agent");
        assertThat(value(context, "llm.gateway.candidate")).isEqualTo("primary");
        assertThat(value(context, "llm.gateway.attempt")).isEqualTo("2");
        assertThat(value(context, "llm.gateway.max_attempts")).isEqualTo("6");
        assertThat(value(context, "llm.gateway.retry_count")).isEqualTo("1");
        assertThat(value(context, "llm.gateway.circuit_state")).isEqualTo("CLOSED");
        assertThat(value(context, "llm.gateway.stream_mode")).isEqualTo("streaming");
        assertThat(value(context, "llm.gateway.error_kind")).isEqualTo("RATE_LIMIT");
    }

    @Test
    void skipsUnsetAndZeroAttributes() {
        var context = new Observation.Context();

        new LlmGatewayObservationFilter().map(context);

        assertThat(context.getHighCardinalityKeyValues().stream().count()).isZero();
    }

    @Test
    void contentFilterWritesPromptAndCompletion() {
        var chatContext = ChatModelObservationContext.builder()
                .prompt(new Prompt("请研究 RAG"))
                .provider("zhipu")
                .build();
        chatContext.setResponse(ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage("研究结论"))))
                .build());

        new ChatModelCompletionContentObservationFilter(true).map(chatContext);

        assertThat(value(chatContext, "gen_ai.prompt")).contains("请研究 RAG");
        assertThat(value(chatContext, "gen_ai.completion")).isEqualTo("研究结论");
    }

    @Test
    void contentFilterSkipsContentWhenDisabled() {
        var chatContext = ChatModelObservationContext.builder()
                .prompt(new Prompt("请研究 RAG"))
                .provider("zhipu")
                .build();

        new ChatModelCompletionContentObservationFilter(false).map(chatContext);

        assertThat(chatContext.getHighCardinalityKeyValues().stream().count()).isZero();
    }

    private static String value(Observation.Context context, String key) {
        var keyValue = context.getHighCardinalityKeyValue(key);
        return keyValue == null ? null : keyValue.getValue();
    }
}
