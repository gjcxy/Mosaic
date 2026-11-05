package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.List;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LlmGatewayTest {

    private final ChatModel mainAgentModel = mock(ChatModel.class);
    private final ChatModel planModel = mock(ChatModel.class);
    private final LlmCallCounter callCounter = new LlmCallCounter();
    private final LlmCallLogger callLogger = mock(LlmCallLogger.class);
    private final LlmGateway gateway = new DefaultLlmGateway(
            routes(), callCounter, callLogger,
            new LlmRetryPolicy(retryConfig()),
            new LlmBulkhead(new LlmGatewayProperties.Bulkhead()),
            new LlmCircuitBreakerRegistry(new LlmGatewayProperties.CircuitBreaker()),
            new LlmMetrics(new SimpleMeterRegistry()));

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
    void retriesTransientFailures() {
        var response = mock(ChatResponse.class);
        when(mainAgentModel.call(any(Prompt.class)))
                .thenThrow(new RuntimeException("500 Internal Server Error"))
                .thenReturn(response);

        assertThat(gateway.call(LlmRole.MAIN_AGENT, new Prompt("hi"))).isSameAs(response);

        verify(mainAgentModel, times(2)).call(any(Prompt.class));
        assertThat(callCounter.drain()).isEqualTo(2);
    }

    @Test
    void doesNotRetryAuthErrors() {
        when(mainAgentModel.call(any(Prompt.class)))
                .thenThrow(new RuntimeException("401 Unauthorized"));

        assertThatThrownBy(() -> gateway.call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                .isInstanceOf(RuntimeException.class);

        verify(mainAgentModel, times(1)).call(any(Prompt.class));
        assertThat(callCounter.drain()).isEqualTo(1);
    }

    @Test
    void logsFailureAndRethrows() {
        when(mainAgentModel.call(any(Prompt.class)))
                .thenThrow(new IllegalStateException("400 Bad Request: invalid model"));

        // 单候选路由的全部失败由终结降级 FAIL 收尾，原异常挂在 cause 上
        assertThatThrownBy(() -> gateway.call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                .isInstanceOf(LlmGatewayException.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .hasMessageContaining("primary");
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
    void streamErrorEndsWithTerminalFailureAndLogsError() {
        when(mainAgentModel.stream(any(Prompt.class)))
                .thenReturn(Flux.error(new IllegalStateException("401 Unauthorized")));

        assertThatThrownBy(() -> gateway.stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .collectList().block())
                .isInstanceOf(LlmGatewayException.class)
                .hasMessageContaining("main-agent");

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

    private Map<LlmRole, LlmRoute> routes() {
        return Map.of(
                LlmRole.MAIN_AGENT, new LlmRoute(LlmRole.MAIN_AGENT,
                        List.of(new LlmCandidate("primary", mainAgentModel, true, true)),
                        TerminalDegradation.fail()),
                LlmRole.PLAN_AGENT, new LlmRoute(LlmRole.PLAN_AGENT,
                        List.of(new LlmCandidate("primary", planModel, true, true)),
                        TerminalDegradation.fail()));
    }

    private static LlmGatewayProperties.Retry retryConfig() {
        var config = new LlmGatewayProperties.Retry();
        config.setInitialBackoffMs(0);
        config.setJitter(false);
        return config;
    }
}
