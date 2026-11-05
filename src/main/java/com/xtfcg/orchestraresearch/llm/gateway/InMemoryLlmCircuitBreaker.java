package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;

/**
 * 进程内轻量熔断状态机：CLOSED / OPEN / HALF_OPEN。
 * <p>
 * CLOSED 按滑动窗口统计失败率，达到阈值打开；OPEN 冷却到期进入 HALF_OPEN；
 * HALF_OPEN 只放行 {@code half-open-permits} 个试探请求，成功达标回 CLOSED，任一失败立即回 OPEN。
 * 时钟由外部注入，便于单测推进时间。
 */
@Slf4j
public class InMemoryLlmCircuitBreaker implements LlmCircuitBreaker {

    private final LlmRole role;
    private final String candidateId;
    private final LlmGatewayProperties.CircuitBreaker config;
    private final Clock clock;

    /** 滑动窗口：true 表示失败 */
    private final boolean[] window;
    private int cursor;
    private int recorded;

    private State state = State.CLOSED;
    private long openedAtMillis;
    private int halfOpenInFlight;
    private int halfOpenSuccesses;
    private String lastFailure = "";

    public InMemoryLlmCircuitBreaker(LlmRole role,
                                     String candidateId,
                                     LlmGatewayProperties.CircuitBreaker config,
                                     Clock clock) {
        this.role = role;
        this.candidateId = candidateId;
        this.config = config;
        this.clock = clock;
        this.window = new boolean[Math.max(1, config.getSlidingWindowSize())];
    }

    @Override
    public synchronized boolean allowRequest() {
        refreshOpenState();
        if (state == State.OPEN) {
            return false;
        }
        if (state == State.HALF_OPEN) {
            if (halfOpenInFlight >= config.getHalfOpenPermits()) {
                return false;
            }
            halfOpenInFlight++;
        }
        return true;
    }

    @Override
    public synchronized void onSuccess() {
        switch (state) {
            case CLOSED -> record(false);
            case HALF_OPEN -> {
                releaseHalfOpenPermit();
                halfOpenSuccesses++;
                if (halfOpenSuccesses >= config.getHalfOpenPermits()) {
                    resetToClosed();
                }
            }
            case OPEN -> {
                // 迟到的成功结果：OPEN 期间不应有新请求，忽略
            }
        }
    }

    @Override
    public synchronized void onFailure() {
        switch (state) {
            case CLOSED -> record(true);
            case HALF_OPEN -> {
                releaseHalfOpenPermit();
                open("半开试探失败");
            }
            case OPEN -> {
                // 已在熔断中，保持打开
            }
        }
    }

    @Override
    public synchronized void onIgnored() {
        if (state == State.HALF_OPEN) {
            releaseHalfOpenPermit();
        }
    }

    @Override
    public synchronized State state() {
        refreshOpenState();
        return state;
    }

    @Override
    public synchronized long openUntilEpochMs() {
        refreshOpenState();
        return state == State.OPEN ? openUntilMillis() : 0;
    }

    @Override
    public synchronized String lastFailure() {
        return lastFailure;
    }

    private void record(boolean failure) {
        window[cursor] = failure;
        cursor = (cursor + 1) % window.length;
        if (recorded < window.length) {
            recorded++;
        }
        if (recorded < config.getMinimumCalls()) {
            return;
        }
        int failures = 0;
        for (int i = 0; i < recorded; i++) {
            if (window[i]) {
                failures++;
            }
        }
        double rate = (double) failures / recorded;
        if (rate >= config.getFailureRateThreshold()) {
            open("失败率 " + Math.round(rate * 100) + "% (" + failures + "/" + recorded + ")");
        }
    }

    private void open(String reason) {
        state = State.OPEN;
        openedAtMillis = clock.millis();
        halfOpenInFlight = 0;
        halfOpenSuccesses = 0;
        lastFailure = reason;
        log.warn("LLM 候选 [{}:{}] 熔断打开：{}，{}s 后进入半开",
                role.configKey(), candidateId, reason, config.getOpenSeconds());
    }

    private void refreshOpenState() {
        if (state == State.OPEN && clock.millis() >= openUntilMillis()) {
            state = State.HALF_OPEN;
            halfOpenInFlight = 0;
            halfOpenSuccesses = 0;
            resetWindow();
            log.info("LLM 候选 [{}:{}] 熔断冷却结束，进入半开（试探许可 {}）",
                    role.configKey(), candidateId, config.getHalfOpenPermits());
        }
    }

    private void resetToClosed() {
        state = State.CLOSED;
        halfOpenInFlight = 0;
        halfOpenSuccesses = 0;
        resetWindow();
        log.info("LLM 候选 [{}:{}] 半开试探成功，熔断关闭", role.configKey(), candidateId);
    }

    private void releaseHalfOpenPermit() {
        if (halfOpenInFlight > 0) {
            halfOpenInFlight--;
        }
    }

    private void resetWindow() {
        cursor = 0;
        recorded = 0;
        java.util.Arrays.fill(window, false);
    }

    private long openUntilMillis() {
        return openedAtMillis + config.getOpenSeconds() * 1000L;
    }
}
