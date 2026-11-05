package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class LlmRetryPolicyTest {

    private final MutableClock clock = new MutableClock();

    @Test
    void maxAttemptsFollowsErrorKind() {
        var policy = policy(retryConfig());

        assertThat(policy.maxAttempts(LlmErrorKind.RATE_LIMIT)).isEqualTo(6);
        assertThat(policy.maxAttempts(LlmErrorKind.TRANSIENT)).isEqualTo(3);
        assertThat(policy.maxAttempts(LlmErrorKind.TIMEOUT)).isEqualTo(3);
        assertThat(policy.maxAttempts(LlmErrorKind.UNKNOWN)).isEqualTo(2);

        assertThat(policy.maxAttempts(LlmErrorKind.CANCELLED)).isEqualTo(1);
        assertThat(policy.maxAttempts(LlmErrorKind.AUTH)).isEqualTo(1);
        assertThat(policy.maxAttempts(LlmErrorKind.BAD_REQUEST)).isEqualTo(1);
        assertThat(policy.maxAttempts(LlmErrorKind.BUSY)).isEqualTo(1);
    }

    @Test
    void backoffGrowsExponentiallyAndIsCapped() {
        var policy = policy(retryConfig());

        assertThat(policy.backoffMs(1, LlmErrorKind.RATE_LIMIT, new RuntimeException())).isEqualTo(1000);
        assertThat(policy.backoffMs(2, LlmErrorKind.RATE_LIMIT, new RuntimeException())).isEqualTo(2000);
        assertThat(policy.backoffMs(3, LlmErrorKind.RATE_LIMIT, new RuntimeException())).isEqualTo(4000);
        assertThat(policy.backoffMs(5, LlmErrorKind.RATE_LIMIT, new RuntimeException())).isEqualTo(16000);
        assertThat(policy.backoffMs(6, LlmErrorKind.RATE_LIMIT, new RuntimeException())).isEqualTo(20000);
    }

    @Test
    void jitterStaysWithinExponentialBase() {
        var config = retryConfig();
        config.setJitter(true);
        var policy = policy(config);

        for (int i = 0; i < 50; i++) {
            assertThat(policy.backoffMs(3, LlmErrorKind.RATE_LIMIT, new RuntimeException()))
                    .isBetween(0L, 4000L);
        }
    }

    @Test
    void retryAfterOverridesBackoff() {
        var policy = policy(retryConfig());

        assertThat(policy.backoffMs(1, LlmErrorKind.RATE_LIMIT,
                new RuntimeException("429 Too Many Requests, Retry-After: 7"))).isEqualTo(7000);
        assertThat(policy.backoffMs(1, LlmErrorKind.RATE_LIMIT,
                new RuntimeException("retry-after: 60"))).isEqualTo(20000);
    }

    @Test
    void retryAfterCanBeDisabled() {
        var config = retryConfig();
        config.setHonorRetryAfter(false);
        var policy = policy(config);

        assertThat(policy.backoffMs(1, LlmErrorKind.RATE_LIMIT,
                new RuntimeException("Retry-After: 7"))).isEqualTo(1000);
    }

    @Test
    void budgetExhaustsAndRefills() {
        var config = retryConfig();
        config.getBudget().setPermitsPerMinute(2);
        var policy = policy(config);

        assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "primary")).isTrue();
        assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "primary")).isTrue();
        assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "primary")).isFalse();

        clock.advance(Duration.ofMinutes(1));
        assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "primary")).isTrue();
    }

    @Test
    void budgetIsIsolatedPerRoleAndCandidate() {
        var config = retryConfig();
        config.getBudget().setPermitsPerMinute(1);
        var policy = policy(config);

        assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "primary")).isTrue();
        assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "primary")).isFalse();
        assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "ark-main-fallback")).isTrue();
        assertThat(policy.tryConsumeBudget(LlmRole.PLAN_AGENT, "primary")).isTrue();
    }

    @Test
    void disabledBudgetAlwaysAllows() {
        var config = retryConfig();
        config.getBudget().setEnabled(false);
        config.getBudget().setPermitsPerMinute(1);
        var policy = policy(config);

        for (int i = 0; i < 10; i++) {
            assertThat(policy.tryConsumeBudget(LlmRole.MAIN_AGENT, "primary")).isTrue();
        }
    }

    @Test
    void sleepDelegatesToInjectedSleeper() {
        var slept = new ArrayList<Long>();
        var policy = new LlmRetryPolicy(retryConfig(), slept::add, clock);

        policy.sleep(123);

        assertThat(slept).containsExactly(123L);
    }

    private LlmRetryPolicy policy(LlmGatewayProperties.Retry config) {
        return new LlmRetryPolicy(config, millis -> { }, clock);
    }

    private static LlmGatewayProperties.Retry retryConfig() {
        var config = new LlmGatewayProperties.Retry();
        config.setInitialBackoffMs(1000);
        config.setMaxBackoffMs(20000);
        config.setJitter(false);
        return config;
    }
}
