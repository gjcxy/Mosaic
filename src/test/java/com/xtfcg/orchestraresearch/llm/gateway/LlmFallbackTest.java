package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.agent.TaskCancelledException;
import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.util.Map;

import static com.xtfcg.orchestraresearch.llm.gateway.LlmCircuitBreaker.State.OPEN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LlmFallbackTest {

    private final ChatModel primary = mock(ChatModel.class);
    private final ChatModel fallback = mock(ChatModel.class);
    private final LlmCallCounter callCounter = new LlmCallCounter();
    private final LlmCallLogger callLogger = mock(LlmCallLogger.class);
    private final LlmCircuitBreakerRegistry circuitBreakers =
            new LlmCircuitBreakerRegistry(breakerConfig());

    @Test
    void fallsBackAfterPrimaryRetriesExhausted() {
        var response = mock(ChatResponse.class);
        when(primary.call(any(Prompt.class))).thenThrow(new RuntimeException("429 Too Many Requests"));
        when(fallback.call(any(Prompt.class))).thenReturn(response);

        assertThat(gateway(TerminalDegradation.fail()).call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                .isSameAs(response);

        verify(primary, times(6)).call(any(Prompt.class));
        verify(fallback, times(1)).call(any(Prompt.class));
        assertThat(circuitBreakers.get(LlmRole.MAIN_AGENT, "primary").state()).isEqualTo(OPEN);
    }

    @Test
    void skipsPrimaryWhenCircuitOpen() {
        var breaker = circuitBreakers.get(LlmRole.MAIN_AGENT, "primary");
        breaker.onFailure();
        breaker.onFailure();
        var response = mock(ChatResponse.class);
        when(fallback.call(any(Prompt.class))).thenReturn(response);

        assertThat(gateway(TerminalDegradation.fail()).call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                .isSameAs(response);

        verifyNoInteractions(primary);
        verify(fallback).call(any(Prompt.class));
    }

    @Test
    void failsWhenAllCandidatesFail() {
        when(primary.call(any(Prompt.class))).thenThrow(new RuntimeException("500 Internal Server Error"));
        when(fallback.call(any(Prompt.class))).thenThrow(new RuntimeException("503 Service Unavailable"));

        assertThatThrownBy(() -> gateway(TerminalDegradation.fail())
                .call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                .isInstanceOf(LlmGatewayException.class)
                .hasMessageContaining("main-agent")
                .hasMessageContaining("primary")
                .hasMessageContaining("ark-main-fallback");

        verify(primary, times(3)).call(any(Prompt.class));
        verify(fallback, times(3)).call(any(Prompt.class));
    }

    @Test
    void returnsEmptyResponseWhenTerminalIsEmpty() {
        when(primary.call(any(Prompt.class))).thenThrow(new RuntimeException("401 Unauthorized"));
        when(fallback.call(any(Prompt.class))).thenThrow(new RuntimeException("401 Unauthorized"));

        var response = gateway(TerminalDegradation.empty())
                .call(LlmRole.MAIN_AGENT, new Prompt("hi"));

        assertThat(response.getResult().getOutput().getText()).isEmpty();
    }

    @Test
    void cancellationDoesNotFallBack() {
        when(primary.call(any(Prompt.class))).thenThrow(new TaskCancelledException());

        assertThatThrownBy(() -> gateway(TerminalDegradation.fail())
                .call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                .isInstanceOf(TaskCancelledException.class);

        verify(primary, times(1)).call(any(Prompt.class));
        verifyNoInteractions(fallback);
    }

    @Test
    void busyDoesNotFallBack() {
        var bulkhead = new LlmBulkhead(bulkheadConfig(1, 50));
        var gateway = gateway(TerminalDegradation.fail(), bulkhead);
        bulkhead.acquire();
        try {
            assertThatThrownBy(() -> gateway.call(LlmRole.MAIN_AGENT, new Prompt("hi")))
                    .isInstanceOfSatisfying(LlmGatewayException.class,
                            e -> assertThat(e.kind()).isEqualTo(LlmErrorKind.BUSY));
        } finally {
            bulkhead.release();
        }

        verifyNoInteractions(primary);
        verifyNoInteractions(fallback);
    }

    private LlmGateway gateway(TerminalDegradation terminal) {
        return gateway(terminal, new LlmBulkhead(new LlmGatewayProperties.Bulkhead()));
    }

    private LlmGateway gateway(TerminalDegradation terminal, LlmBulkhead bulkhead) {
        var route = new LlmRoute(LlmRole.MAIN_AGENT,
                List.of(new LlmCandidate("primary", primary, true, true),
                        new LlmCandidate("ark-main-fallback", fallback, false, false)),
                terminal);
        return new DefaultLlmGateway(Map.of(LlmRole.MAIN_AGENT, route),
                callCounter, callLogger, retryPolicy(), bulkhead, circuitBreakers,
                new LlmMetrics(new SimpleMeterRegistry()));
    }

    private static LlmRetryPolicy retryPolicy() {
        var config = new LlmGatewayProperties.Retry();
        config.setInitialBackoffMs(0);
        config.setJitter(false);
        return new LlmRetryPolicy(config);
    }

    private static LlmGatewayProperties.CircuitBreaker breakerConfig() {
        var config = new LlmGatewayProperties.CircuitBreaker();
        config.setSlidingWindowSize(2);
        config.setMinimumCalls(2);
        config.setFailureRateThreshold(0.5);
        config.setOpenSeconds(30);
        config.setHalfOpenPermits(1);
        return config;
    }

    private static LlmGatewayProperties.Bulkhead bulkheadConfig(int maxConcurrentCalls, long acquireTimeoutMs) {
        var config = new LlmGatewayProperties.Bulkhead();
        config.setMaxConcurrentCalls(maxConcurrentCalls);
        config.setAcquireTimeoutMs(acquireTimeoutMs);
        return config;
    }
}
