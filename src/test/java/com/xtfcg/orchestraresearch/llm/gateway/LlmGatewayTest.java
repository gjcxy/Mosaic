package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LlmGatewayTest {

    private final ChatModel mainAgentModel = mock(ChatModel.class);
    private final ChatModel planModel = mock(ChatModel.class);
    private final LlmCallCounter callCounter = new LlmCallCounter();
    private final LlmCallLogger callLogger = mock(LlmCallLogger.class);
    private final LlmGateway gateway = new DefaultLlmGateway(
            Map.of(LlmRole.MAIN_AGENT, mainAgentModel, LlmRole.PLAN_AGENT, planModel),
            callCounter, callLogger);

    @Test
    void passesThroughPrimaryModelResponse() {
        var response = mock(ChatResponse.class);
        when(mainAgentModel.call(any(Prompt.class))).thenReturn(response);

        assertThat(gateway.call(LlmRole.MAIN_AGENT, new Prompt("hi"))).isSameAs(response);
        assertThat(callCounter.drain()).isEqualTo(1);

        var captor = ArgumentCaptor.forClass(LlmCallLog.class);
        verify(callLogger).logCall(captor.capture());
        var entry = captor.getValue();
        assertThat(entry.role()).isEqualTo(LlmRole.MAIN_AGENT);
        assertThat(entry.candidate()).isEqualTo("primary");
        assertThat(entry.attempt()).isEqualTo(1);
        assertThat(entry.stream()).isFalse();
        assertThat(entry.outcome()).isEqualTo("success");
        verifyNoInteractions(planModel);
    }

    @Test
    void routesPlanRoleToPlanModel() {
        var response = mock(ChatResponse.class);
        when(planModel.call(any(Prompt.class))).thenReturn(response);

        assertThat(gateway.call(LlmRole.PLAN_AGENT, new Prompt("plan"))).isSameAs(response);

        verify(planModel).call(any(Prompt.class));
        verifyNoInteractions(mainAgentModel);
    }

    @Test
    void logsFailureAndRethrows() {
        when(mainAgentModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> gateway.call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
        assertThat(callCounter.drain()).isEqualTo(1);
        verify(callLogger).logCall(argThat(
                entry -> entry != null && "error".equals(entry.outcome()) && !entry.stream()));
    }

    @Test
    void streamsThroughAndLogsSuccess() {
        var chunk = mock(ChatResponse.class);
        when(mainAgentModel.stream(any(Prompt.class))).thenReturn(Flux.just(chunk));

        var chunks = gateway.stream(LlmRole.MAIN_AGENT, new Prompt("hi")).collectList().block();

        assertThat(chunks).containsExactly(chunk);
        assertThat(callCounter.drain()).isEqualTo(1);
        verify(callLogger).logCall(argThat(
                entry -> entry != null && entry.stream() && "success".equals(entry.outcome())));
    }

    @Test
    void streamErrorPropagatesAndLogsError() {
        when(mainAgentModel.stream(any(Prompt.class)))
                .thenReturn(Flux.error(new IllegalStateException("boom")));

        assertThatThrownBy(() -> gateway.stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .collectList().block())
                .isInstanceOf(IllegalStateException.class);

        verify(callLogger).logCall(argThat(
                entry -> entry != null && "error".equals(entry.outcome())));
    }

    @Test
    void streamCancelLogsCancelled() {
        when(mainAgentModel.stream(any(Prompt.class))).thenReturn(Flux.never());

        var subscription = gateway.stream(LlmRole.MAIN_AGENT, new Prompt("hi")).subscribe();
        subscription.dispose();

        assertThat(callCounter.drain()).isEqualTo(1);
        verify(callLogger).logCall(argThat(
                entry -> entry != null && "cancelled".equals(entry.outcome())));
    }
}
