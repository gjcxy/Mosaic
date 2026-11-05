package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.agent.TaskCancelledException;
import com.xtfcg.orchestraresearch.llm.LlmRole;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * 统一重试策略：按错误类别决定尝试次数、指数退避 + 全抖动、优先 Retry-After，
 * 并按 (角色, 候选) 的令牌桶限制重试预算。
 */
public class LlmRetryPolicy {

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private static final Pattern RETRY_AFTER = Pattern.compile(
            "retry-after\\s*:?\\s*(\\d+)", Pattern.CASE_INSENSITIVE);

    private final LlmGatewayProperties.Retry config;
    private final Sleeper sleeper;
    private final Clock clock;
    private final Map<String, TokenBucket> budgets = new ConcurrentHashMap<>();

    public LlmRetryPolicy(LlmGatewayProperties.Retry config) {
        this(config, Thread::sleep, Clock.systemUTC());
    }

    public LlmRetryPolicy(LlmGatewayProperties.Retry config, Sleeper sleeper, Clock clock) {
        this.config = config;
        this.sleeper = sleeper;
        this.clock = clock;
    }

    /** 最大尝试次数（含首次）；不可重试类别返回 1 */
    public int maxAttempts(LlmErrorKind kind) {
        return switch (kind) {
            case RATE_LIMIT -> config.getRateLimitMaxAttempts();
            case TRANSIENT -> config.getTransientMaxAttempts();
            case TIMEOUT -> config.getTimeoutMaxAttempts();
            case UNKNOWN -> config.getUnknownMaxAttempts();
            default -> 1;
        };
    }

    /**
     * 第 attempt 次尝试失败后的等待时长：Retry-After 优先，否则指数退避；
     * 开启抖动时返回 [0, 指数基值] 内随机值，全部受 max-backoff-ms 封顶。
     */
    public long backoffMs(int attempt, LlmErrorKind kind, Throwable cause) {
        if (config.isHonorRetryAfter()) {
            long retryAfterMs = parseRetryAfterMs(cause);
            if (retryAfterMs >= 0) {
                return Math.min(retryAfterMs, config.getMaxBackoffMs());
            }
        }
        long base = Math.min(config.getInitialBackoffMs() * (1L << Math.min(attempt - 1, 20)),
                config.getMaxBackoffMs());
        return config.isJitter() ? ThreadLocalRandom.current().nextLong(base + 1) : base;
    }

    /** 是否还有重试预算；预算关闭时恒为 true */
    public boolean tryConsumeBudget(LlmRole role, String candidateId) {
        if (!config.getBudget().isEnabled()) {
            return true;
        }
        return budgets.computeIfAbsent(role.configKey() + ":" + candidateId,
                        ignored -> new TokenBucket(config.getBudget().getPermitsPerMinute(), clock.millis()))
                .tryConsume(clock.millis());
    }

    /** 退避等待；等待被中断视为任务取消 */
    public void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TaskCancelledException("LLM 重试等待被中断", e);
        }
    }

    private static long parseRetryAfterMs(Throwable cause) {
        for (var current = cause; current != null; current = current.getCause()) {
            var message = current.getMessage();
            if (message == null) {
                continue;
            }
            var matcher = RETRY_AFTER.matcher(message);
            if (matcher.find()) {
                return Long.parseLong(matcher.group(1)) * 1000L;
            }
        }
        return -1;
    }

    private static final class TokenBucket {

        private final int capacity;
        private double tokens;
        private long lastRefillMillis;

        TokenBucket(int capacity, long nowMillis) {
            this.capacity = Math.max(1, capacity);
            this.tokens = this.capacity;
            this.lastRefillMillis = nowMillis;
        }

        synchronized boolean tryConsume(long nowMillis) {
            tokens = Math.min(capacity,
                    tokens + (nowMillis - lastRefillMillis) * (double) capacity / 60_000.0);
            lastRefillMillis = nowMillis;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}
