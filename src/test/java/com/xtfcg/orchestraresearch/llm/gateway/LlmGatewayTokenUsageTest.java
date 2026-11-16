package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 网关每次候选调用记录 token usage：进程计数与低基数指标都要能看到。
 */
class LlmGatewayTokenUsageTest {

    @Test
    void blockingCallRecordsInputAndOutputTokens() {
        var model = mock(ChatModel.class);
        var response = mock(ChatResponse.class);
        var metadata = mock(ChatResponseMetadata.class);
        var usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(10);
        when(usage.getCompletionTokens()).thenReturn(5);
        when(metadata.getUsage()).thenReturn(usage);
        when(response.getMetadata()).thenReturn(metadata);
        when(model.call(any(Prompt.class))).thenReturn(response);

        var tokenCounter = new LlmTokenCounter();
        var registry = new SimpleMeterRegistry();
        var metrics = new LlmMetrics(registry);
        var route = new LlmRoute(LlmRole.MAIN_AGENT,
                List.of(new LlmCandidate("primary", model, true, true)),
                TerminalDegradation.fail());
        var gateway = new DefaultLlmGateway(Map.of(LlmRole.MAIN_AGENT, route),
                new LlmCallCounter(), mock(LlmCallLogger.class),
                new LlmRetryPolicy(new LlmGatewayProperties.Retry()),
                new LlmBulkhead(new LlmGatewayProperties.Bulkhead()),
                new LlmCircuitBreakerRegistry(new LlmGatewayProperties.CircuitBreaker()),
                metrics, tokenCounter);

        gateway.call(LlmRole.MAIN_AGENT, new Prompt("hi"));

        var tokens = tokenCounter.drain();
        assertThat(tokens.input()).isEqualTo(10);
        assertThat(tokens.output()).isEqualTo(5);
        assertThat(registry.get("llm.gateway.tokens")
                .tags("role", "main-agent", "candidate", "primary", "type", "input")
                .counter().count()).isEqualTo(10.0);
        assertThat(registry.get("llm.gateway.tokens")
                .tags("role", "main-agent", "candidate", "primary", "type", "output")
                .counter().count()).isEqualTo(5.0);
    }
}
