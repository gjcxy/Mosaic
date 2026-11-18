package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GatewayStreamingTest {

    private final ChatModel primary = mock(ChatModel.class);
    private final ChatModel fallback = mock(ChatModel.class);
    private final LlmCallCounter callCounter = new LlmCallCounter();
    private final LlmCallLogger callLogger = mock(LlmCallLogger.class);
    private final LlmCircuitBreakerRegistry circuitBreakers =
            new LlmCircuitBreakerRegistry(breakerConfig());

    @Test
    void retriesBeforeFirstChunkWithoutDuplicatingOutput() {
        var chunk = mock(ChatResponse.class);
        when(primary.stream(any(Prompt.class)))
                .thenReturn(Flux.error(new RuntimeException("429 Too Many Requests")))
                .thenReturn(Flux.just(chunk));
        var retries = new AtomicInteger();

        var chunks = gateway(TerminalDegradation.fail(), true)
                .stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .contextWrite(ctx -> ctx.put(LlmGateway.RETRY_LISTENER_KEY,
                        (LlmStreamRetryListener) (attempt, maxAttempts, kind, backoffMs) ->
                                retries.incrementAndGet()))
                .collectList()
                .block();

        assertThat(chunks).containsExactly(chunk);
        assertThat(retries).hasValue(1);
        verify(primary, times(2)).stream(any(Prompt.class));
        verifyNoInteractions(fallback);
    }

    @Test
    void doesNotRetryAfterFirstChunk() {
        var chunk = mock(ChatResponse.class);
        when(primary.stream(any(Prompt.class))).thenReturn(
                Flux.concat(Flux.just(chunk), Flux.error(new RuntimeException("500 Internal Server Error"))));

        assertThatThrownBy(() -> gateway(TerminalDegradation.fail(), true)
                .stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .collectList()
                .block())
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("500");

        verify(primary, times(1)).stream(any(Prompt.class));
        verifyNoInteractions(fallback);
    }

    @Test
    void cancellationStopsWithoutRetryOrFallback() {
        when(primary.stream(any(Prompt.class))).thenReturn(Flux.never());

        var subscription = gateway(TerminalDegradation.fail(), true)
                .stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .subscribe();
        subscription.dispose();

        verify(primary, times(1)).stream(any(Prompt.class));
        verifyNoInteractions(fallback);
    }

    @Test
    void timesOutStalledStreamBeforeFirstChunk() {
        when(primary.stream(any(Prompt.class))).thenReturn(Flux.never());
        when(fallback.stream(any(Prompt.class))).thenReturn(Flux.never());

        var thrown = catchThrowable(() -> gateway(TerminalDegradation.fail(), true, 50L)
                .stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .collectList()
                .block(Duration.ofSeconds(2)));

        assertThat(thrown).isInstanceOf(LlmGatewayException.class);
        assertThat(((LlmGatewayException) thrown).kind()).isEqualTo(LlmErrorKind.TIMEOUT);
        verify(primary, times(3)).stream(any(Prompt.class));
        verify(fallback, times(3)).stream(any(Prompt.class));
    }

    @Test
    void fallsBackToNonStreamingCandidateAsSingleChunk() {
        when(primary.stream(any(Prompt.class)))
                .thenReturn(Flux.error(new RuntimeException("429 Too Many Requests")));
        var response = mock(ChatResponse.class);
        when(fallback.call(any(Prompt.class))).thenReturn(response);

        var chunks = gateway(TerminalDegradation.fail(), false)
                .stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .collectList()
                .block();

        assertThat(chunks).containsExactly(response);
        verify(primary, times(6)).stream(any(Prompt.class));
        verify(fallback, times(1)).call(any(Prompt.class));
    }

    @Test
    void failsWhenAllCandidatesFailBeforeFirstChunk() {
        when(primary.stream(any(Prompt.class)))
                .thenReturn(Flux.error(new RuntimeException("401 Unauthorized")));
        when(fallback.stream(any(Prompt.class)))
                .thenReturn(Flux.error(new RuntimeException("401 Unauthorized")));

        assertThatThrownBy(() -> gateway(TerminalDegradation.fail(), true)
                .stream(LlmRole.MAIN_AGENT, new Prompt("hi"))
                .collectList()
                .block())
                .isInstanceOf(LlmGatewayException.class)
                .hasMessageContaining("main-agent");
    }

    private LlmGateway gateway(TerminalDegradation terminal, boolean fallbackStreamingCapable) {
        return gateway(terminal, fallbackStreamingCapable, 60_000L);
    }

    private LlmGateway gateway(TerminalDegradation terminal, boolean fallbackStreamingCapable,
                               long timeoutMs) {
        var route = new LlmRoute(LlmRole.MAIN_AGENT,
                List.of(new LlmCandidate("primary", primary, true, true, timeoutMs),
                        new LlmCandidate("ark-main-fallback", fallback, false, fallbackStreamingCapable,
                                timeoutMs)),
                terminal);
        return new DefaultLlmGateway(Map.of(LlmRole.MAIN_AGENT, route),
                callCounter, callLogger, retryPolicy(),
                new LlmBulkhead(new LlmGatewayProperties.Bulkhead()), circuitBreakers,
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
        return config;
    }
}
