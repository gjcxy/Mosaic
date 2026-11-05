package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;

import java.time.Clock;

import static com.xtfcg.orchestraresearch.llm.gateway.LlmCircuitBreaker.State.CLOSED;
import static com.xtfcg.orchestraresearch.llm.gateway.LlmCircuitBreaker.State.OPEN;
import static org.assertj.core.api.Assertions.assertThat;

class LlmCircuitBreakerRegistryTest {

    @Test
    void isolatesBreakersPerRoleAndCandidate() {
        var registry = new LlmCircuitBreakerRegistry(config(), Clock.systemUTC());

        var mainPrimary = registry.get(LlmRole.MAIN_AGENT, "primary");
        var mainFallback = registry.get(LlmRole.MAIN_AGENT, "ark-main-fallback");
        var planPrimary = registry.get(LlmRole.PLAN_AGENT, "primary");

        mainPrimary.onFailure();
        mainPrimary.onFailure();

        assertThat(mainPrimary.state()).isEqualTo(OPEN);
        assertThat(mainFallback.state()).isEqualTo(CLOSED);
        assertThat(planPrimary.state()).isEqualTo(CLOSED);
        assertThat(registry.get(LlmRole.MAIN_AGENT, "primary")).isSameAs(mainPrimary);
    }

    private static LlmGatewayProperties.CircuitBreaker config() {
        var config = new LlmGatewayProperties.CircuitBreaker();
        config.setSlidingWindowSize(2);
        config.setMinimumCalls(2);
        config.setFailureRateThreshold(0.5);
        return config;
    }
}
