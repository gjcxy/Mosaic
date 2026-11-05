package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LlmMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LlmMetrics metrics = new LlmMetrics(registry);

    @Test
    void recordsCallsRetriesAndFallbacks() {
        metrics.call(LlmRole.MAIN_AGENT, "primary", "success");
        metrics.retry(LlmRole.MAIN_AGENT, "primary", LlmErrorKind.RATE_LIMIT);
        metrics.fallback(LlmRole.MAIN_AGENT, "primary", "ark-main-fallback");

        assertThat(registry.get("llm.gateway.calls")
                .tags("role", "main-agent", "candidate", "primary", "outcome", "success")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("llm.gateway.retries")
                .tags("role", "main-agent", "candidate", "primary", "error_kind", "RATE_LIMIT")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("llm.gateway.fallbacks")
                .tags("role", "main-agent", "from", "primary", "to", "ark-main-fallback")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void circuitStateGaugeReflectsBreakerState() {
        var breaker = new InMemoryLlmCircuitBreaker(LlmRole.MAIN_AGENT, "primary",
                breakerConfig(), new MutableClock());
        metrics.bindCircuitState(LlmRole.MAIN_AGENT, "primary", breaker);

        assertThat(gauge("primary")).isZero();
        breaker.onFailure();
        breaker.onFailure();
        assertThat(gauge("primary")).isEqualTo(2.0);
    }

    @Test
    void metricTagsStayLowCardinality() {
        metrics.call(LlmRole.PLAN_AGENT, "primary", "error");

        var tagKeys = registry.get("llm.gateway.calls").meter().getId().getTags().stream()
                .map(io.micrometer.core.instrument.Tag::getKey)
                .toList();
        assertThat(tagKeys).containsExactlyInAnyOrder("role", "candidate", "outcome");
        assertThat(tagKeys).doesNotContain("taskId", "userId", "prompt");
    }

    private double gauge(String candidate) {
        return registry.get("llm.gateway.circuit.state")
                .tags("role", "main-agent", "candidate", candidate)
                .gauge().value();
    }

    private static LlmGatewayProperties.CircuitBreaker breakerConfig() {
        var config = new LlmGatewayProperties.CircuitBreaker();
        config.setSlidingWindowSize(2);
        config.setMinimumCalls(2);
        config.setFailureRateThreshold(0.5);
        return config;
    }
}
