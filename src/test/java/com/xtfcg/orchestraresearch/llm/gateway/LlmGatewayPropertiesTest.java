package com.xtfcg.orchestraresearch.llm.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class LlmGatewayPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(ctx -> {
            var props = ctx.getBean(LlmGatewayProperties.class);

            assertThat(props.isEnabled()).isFalse();
            assertThat(props.getBulkhead().getMaxConcurrentCalls()).isEqualTo(2);
            assertThat(props.getBulkhead().getAcquireTimeoutMs()).isEqualTo(30000);
            assertThat(props.getRetry().getRateLimitMaxAttempts()).isEqualTo(6);
            assertThat(props.getRetry().getTransientMaxAttempts()).isEqualTo(3);
            assertThat(props.getRetry().isJitter()).isTrue();
            assertThat(props.getRetry().getBudget().getPermitsPerMinute()).isEqualTo(60);
            assertThat(props.getCircuitBreaker().getSlidingWindowSize()).isEqualTo(20);
            assertThat(props.getCircuitBreaker().getFailureRateThreshold()).isEqualTo(0.5);
            assertThat(props.getRoles()).isEmpty();
        });
    }

    @Test
    void bindsRolesAndCandidates() {
        runner.withPropertyValues(
                "xtfcg.ai.gateway.enabled=true",
                "xtfcg.ai.gateway.bulkhead.max-concurrent-calls=5",
                "xtfcg.ai.gateway.retry.transient-max-attempts=4",
                "xtfcg.ai.gateway.retry.budget.permits-per-minute=30",
                "xtfcg.ai.gateway.circuit-breaker.open-seconds=45",
                "xtfcg.ai.gateway.roles.main-agent.candidates[0].id=primary",
                "xtfcg.ai.gateway.roles.main-agent.candidates[0].primary=true",
                "xtfcg.ai.gateway.roles.main-agent.candidates[1].id=ark-main-fallback",
                "xtfcg.ai.gateway.roles.main-agent.candidates[1].base-url=https://ark.example/api/",
                "xtfcg.ai.gateway.roles.main-agent.candidates[1].api-key=test-key",
                "xtfcg.ai.gateway.roles.main-agent.candidates[1].model-name=deepseek-v4-flash",
                "xtfcg.ai.gateway.roles.main-agent.candidates[1].timeout-ms=9000",
                "xtfcg.ai.gateway.roles.main-agent.terminal-degradation=FAIL",
                "xtfcg.ai.gateway.roles.plan-agent.terminal-degradation=EMPTY"
        ).run(ctx -> {
            var props = ctx.getBean(LlmGatewayProperties.class);

            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getBulkhead().getMaxConcurrentCalls()).isEqualTo(5);
            assertThat(props.getRetry().getTransientMaxAttempts()).isEqualTo(4);
            assertThat(props.getRetry().getBudget().getPermitsPerMinute()).isEqualTo(30);
            assertThat(props.getCircuitBreaker().getOpenSeconds()).isEqualTo(45);

            var route = props.getRoles().get("main-agent");
            assertThat(route.getTerminalDegradation()).isEqualTo("FAIL");
            assertThat(route.getCandidates()).hasSize(2);

            var primary = route.getCandidates().get(0);
            assertThat(primary.getId()).isEqualTo("primary");
            assertThat(primary.isPrimary()).isTrue();

            var fallback = route.getCandidates().get(1);
            assertThat(fallback.getId()).isEqualTo("ark-main-fallback");
            assertThat(fallback.getBaseUrl()).isEqualTo("https://ark.example/api/");
            assertThat(fallback.getApiKey()).isEqualTo("test-key");
            assertThat(fallback.getModelName()).isEqualTo("deepseek-v4-flash");
            assertThat(fallback.getTimeoutMs()).isEqualTo(9000);
            assertThat(fallback.isStream()).isFalse();

            assertThat(props.getRoles().get("plan-agent").getTerminalDegradation()).isEqualTo("EMPTY");
        });
    }

    @Test
    void candidateDefaultsApply() {
        var candidate = new LlmCandidateProperties();

        assertThat(candidate.getTimeoutMs()).isEqualTo(60000);
        assertThat(candidate.isPrimary()).isFalse();
        assertThat(candidate.isStream()).isFalse();
    }

    @Configuration
    @EnableConfigurationProperties(LlmGatewayProperties.class)
    static class TestConfig {
    }
}
