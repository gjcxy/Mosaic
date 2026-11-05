package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class LlmGatewayHealthIndicatorTest {

    private final LlmCircuitBreakerRegistry circuitBreakers =
            new LlmCircuitBreakerRegistry(breakerConfig());
    private final LlmGatewayHealthIndicator indicator = new LlmGatewayHealthIndicator(routes(), circuitBreakers);

    @Test
    void isUpWhenAllCandidatesClosed() {
        assertThat(indicator.health().getStatus().getCode()).isEqualTo("UP");
    }

    @Test
    void isDegradedWhenOneCandidateOpenButAnotherAvailable() {
        trip("primary");

        var health = indicator.health();

        assertThat(health.getStatus().getCode()).isEqualTo("DEGRADED");
        assertThat(health.getDetails()).containsKey("main-agent");
    }

    @Test
    void isDownWhenAllCandidatesOfARoleOpen() {
        trip("primary");
        trip("ark-main-fallback");

        assertThat(indicator.health().getStatus().getCode()).isEqualTo("DOWN");
    }

    private void trip(String candidateId) {
        var breaker = circuitBreakers.get(LlmRole.MAIN_AGENT, candidateId);
        breaker.onFailure();
        breaker.onFailure();
    }

    private static Map<LlmRole, LlmRoute> routes() {
        var route = new LlmRoute(LlmRole.MAIN_AGENT,
                List.of(new LlmCandidate("primary", mock(ChatModel.class), true, true),
                        new LlmCandidate("ark-main-fallback", mock(ChatModel.class), false, true)),
                TerminalDegradation.fail());
        return Map.of(LlmRole.MAIN_AGENT, route);
    }

    private static LlmGatewayProperties.CircuitBreaker breakerConfig() {
        var config = new LlmGatewayProperties.CircuitBreaker();
        config.setSlidingWindowSize(2);
        config.setMinimumCalls(2);
        config.setFailureRateThreshold(0.5);
        return config;
    }
}
