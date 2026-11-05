package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static com.xtfcg.orchestraresearch.llm.gateway.LlmCircuitBreaker.State.CLOSED;
import static com.xtfcg.orchestraresearch.llm.gateway.LlmCircuitBreaker.State.HALF_OPEN;
import static com.xtfcg.orchestraresearch.llm.gateway.LlmCircuitBreaker.State.OPEN;

class InMemoryLlmCircuitBreakerTest {

    private final MutableClock clock = new MutableClock();

    @Test
    void opensWhenFailureRateReachesThreshold() {
        var breaker = breaker(config(4, 4, 0.5, 30, 1));

        breaker.onSuccess();
        breaker.onSuccess();
        breaker.onFailure();
        breaker.onFailure();

        assertThat(breaker.state()).isEqualTo(OPEN);
        assertThat(breaker.allowRequest()).isFalse();
    }

    @Test
    void staysClosedBelowMinimumCalls() {
        var breaker = breaker(config(4, 4, 0.5, 30, 1));

        breaker.onFailure();
        breaker.onFailure();
        breaker.onFailure();

        assertThat(breaker.state()).isEqualTo(CLOSED);
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    void staysClosedBelowFailureThreshold() {
        var breaker = breaker(config(4, 4, 0.5, 30, 1));

        breaker.onSuccess();
        breaker.onFailure();
        breaker.onSuccess();
        breaker.onSuccess();

        assertThat(breaker.state()).isEqualTo(CLOSED);
    }

    @Test
    void slidesWindowPastOldFailures() {
        var breaker = breaker(config(3, 3, 0.7, 30, 1));

        breaker.onFailure();
        breaker.onFailure();
        breaker.onSuccess();   // 2/3 = 67%，未达 70%
        assertThat(breaker.state()).isEqualTo(CLOSED);

        breaker.onSuccess();   // 最近 3 次：失败、成功、成功 = 33%
        breaker.onFailure();   // 最近 3 次：成功、成功、失败 = 33%
        assertThat(breaker.state()).isEqualTo(CLOSED);
    }

    @Test
    void entersHalfOpenAfterCooldown() {
        var breaker = trip();

        clock.advance(Duration.ofSeconds(29));
        assertThat(breaker.state()).isEqualTo(OPEN);
        assertThat(breaker.allowRequest()).isFalse();

        clock.advance(Duration.ofSeconds(1));
        assertThat(breaker.state()).isEqualTo(HALF_OPEN);
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    void halfOpenPermitsLimitConcurrentTrials() {
        var breaker = breaker(config(2, 2, 0.5, 30, 2));
        breaker.onFailure();
        breaker.onFailure();
        clock.advance(Duration.ofSeconds(30));

        assertThat(breaker.allowRequest()).isTrue();
        assertThat(breaker.allowRequest()).isTrue();
        assertThat(breaker.allowRequest()).isFalse();
    }

    @Test
    void halfOpenSuccessClosesBreaker() {
        var breaker = trip();
        clock.advance(Duration.ofSeconds(30));
        assertThat(breaker.allowRequest()).isTrue();

        breaker.onSuccess();

        assertThat(breaker.state()).isEqualTo(CLOSED);
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    void halfOpenFailureReopensBreaker() {
        var breaker = trip();
        clock.advance(Duration.ofSeconds(30));
        assertThat(breaker.allowRequest()).isTrue();

        breaker.onFailure();

        assertThat(breaker.state()).isEqualTo(OPEN);
        assertThat(breaker.allowRequest()).isFalse();

        clock.advance(Duration.ofSeconds(30));
        assertThat(breaker.state()).isEqualTo(HALF_OPEN);
    }

    @Test
    void ignoredCallsDoNotCountAsFailures() {
        var breaker = breaker(config(4, 4, 0.5, 30, 1));

        breaker.onFailure();
        for (int i = 0; i < 10; i++) {
            breaker.onIgnored();
        }

        assertThat(breaker.state()).isEqualTo(CLOSED);
    }

    @Test
    void ignoredCallReleasesHalfOpenPermit() {
        var breaker = trip();
        clock.advance(Duration.ofSeconds(30));

        assertThat(breaker.allowRequest()).isTrue();
        assertThat(breaker.allowRequest()).isFalse();

        breaker.onIgnored();

        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    void exposesOpenUntilAndLastFailure() {
        var breaker = trip();

        assertThat(breaker.state()).isEqualTo(OPEN);
        assertThat(breaker.openUntilEpochMs()).isEqualTo(clock.millis() + 30_000);
        assertThat(breaker.lastFailure()).contains("失败率");
    }

    private InMemoryLlmCircuitBreaker trip() {
        var breaker = breaker(config(2, 2, 0.5, 30, 1));
        breaker.onFailure();
        breaker.onFailure();
        assertThat(breaker.state()).isEqualTo(OPEN);
        return breaker;
    }

    private InMemoryLlmCircuitBreaker breaker(LlmGatewayProperties.CircuitBreaker config) {
        return new InMemoryLlmCircuitBreaker(LlmRole.MAIN_AGENT, "primary", config, clock);
    }

    private static LlmGatewayProperties.CircuitBreaker config(int window,
                                                              int minimumCalls,
                                                              double threshold,
                                                              int openSeconds,
                                                              int halfOpenPermits) {
        var config = new LlmGatewayProperties.CircuitBreaker();
        config.setSlidingWindowSize(window);
        config.setMinimumCalls(minimumCalls);
        config.setFailureRateThreshold(threshold);
        config.setOpenSeconds(openSeconds);
        config.setHalfOpenPermits(halfOpenPermits);
        return config;
    }

    private static final class MutableClock extends Clock {

        private Instant instant = Instant.parse("2026-01-01T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }
    }
}
