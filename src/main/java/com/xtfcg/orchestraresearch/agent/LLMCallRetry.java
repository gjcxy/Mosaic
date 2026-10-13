package com.xtfcg.orchestraresearch.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.retry.RetryCallback;
import org.springframework.retry.context.RetryContextSupport;

import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 大模型调用限流重试工具
 * <p>
 * 免费模型（GLM-4.7-Flash）并发受限时 DashScope 网关返回 HTTP 429（code 1305，
 * "当前模型并发比较高，请稍后重试"）。该错误在 spring-ai-alibaba 中被归类为
 * NonTransientAiException（不参与框架默认重试策略），导致整个任务链在入口
 * （Planner 规划）直接失败，子 Agent（研究员/分析师）根本得不到执行机会。
 * <p>
 * 此处在调用点做显式退避重试：ReAct 循环与
 * 单轮生成（{@link GenerationBaseAgent#solve}）两条 LLM 调用路径统一接入。
 * <p>
 * 全局并发闸门：并行采集（同轮同 groupId 多 Researcher）会使多个线程同时请求
 * 免费模型，瞬时并发撞上限流窗口且退避"同睡同醒"互相放大（惊群）。闸门在每次
 * 尝试前排队获取许可，把"事后重试"变成"事前节流"——进程内同时发出的 LLM 请求
 * 不超过配置值（xtfcg.ai.llm.max-concurrency），429 从源头消失。
 */
@Slf4j
public final class LLMCallRetry {

    /** 限流重试次数上限：1 次初始 + 5 次重试（免费模型限流窗口长，原 4 次易在持续限流下耗尽） */
    private static final int MAX_ATTEMPTS = 6;
    /** 瞬时错误（5xx）重试次数的默认值（1 次初始 + 2 次重试），可由配置覆盖（见 configureTransientMaxAttempts） */
    private static final int DEFAULT_TRANSIENT_RETRIES = 2;
    /** 瞬时错误（5xx）尝试次数上限：重试过多会把任务步数预算烧在等待上 */
    private static volatile int transientMaxAttempts = DEFAULT_TRANSIENT_RETRIES + 1;
    private static final long INITIAL_BACKOFF_MS = 1000;
    /** 退避上限：免费模型 429 限流窗口通常 30s 级别，原 8s 上限等不到配额恢复 */
    private static final long MAX_BACKOFF_MS = 20000;
    /** 等待并发闸门许可的超时：防止调用点异常导致许可永不释放时整个应用挂死 */
    private static final long GATE_ACQUIRE_TIMEOUT_SECONDS = 30;

    /** 全局并发闸门默认许可数（启动期由 {@link com.xtfcg.orchestraresearch.config.LLMRateLimitConfig} 按配置覆盖） */
    private static final int DEFAULT_MAX_CONCURRENCY = 2;
    private static volatile Semaphore llmGate = new Semaphore(DEFAULT_MAX_CONCURRENCY, true);

    /**
     * LLM 调用总次数计数（每次尝试 +1，含重试），供任务计时日志统计调用量
     */
    private static final AtomicLong CALL_COUNT = new AtomicLong(0);

    /** 限流判定特征串：网关异常消息命中任一即视为可重试限流（中英文网关通用，小写匹配） */
    private static final String[] RATE_LIMIT_MARKERS = {
            "429", "1305", "并发", "rate limit", "rate-limit", "too many requests",
            "retry-after", "rpm", "tpm", "qps"
    };

    /** 瞬时服务端错误特征串：网关 5xx（智谱等 OpenAI 兼容端点偶发 Internal Server Error），重试次数少于限流 */
    private static final String[] TRANSIENT_MARKERS = {
            "500", "502", "503", "504", "internal server error", "bad gateway",
            "service unavailable", "gateway timeout", "server error"
    };

    /**
     * 运行时调整并发闸门许可数（幂等，仅应用启动期调用）。
     * 重建时在途请求持有旧闸门许可，与新旧闸门互不影响，无并发问题。
     */
    public static void configureMaxConcurrency(int permits) {
        if (permits < 1) {
            permits = 1;
        }
        llmGate = new Semaphore(permits, true);
    }

    /**
     * 瞬时错误（5xx）重试次数配置（1 次初始 + 该值次重试；默认 {@value #DEFAULT_TRANSIENT_RETRIES}），
     * 启动期由 {@link com.xtfcg.orchestraresearch.config.LLMRateLimitConfig} 按配置覆盖。
     */
    public static void configureTransientMaxAttempts(int retries) {
        transientMaxAttempts = Math.max(1, retries) + 1;
    }

    /**
     * 限流判定：异常链任一节点带限流特征串即视为可重试限流，
     * 其他错误（鉴权失败、参数非法等）不重试直接抛出，避免掩盖真实故障。
     */
    private static boolean isRateLimit(Throwable t) {
        return matches(t, RATE_LIMIT_MARKERS);
    }

    /**
     * 瞬时服务端错误判定（5xx：Internal Server Error / Bad Gateway / Service Unavailable / Gateway Timeout）。
     * 与限流同一退避路径，但重试上限更小。
     */
    private static boolean isTransient(Throwable t) {
        return matches(t, TRANSIENT_MARKERS);
    }

    private static boolean matches(Throwable t, String[] markers) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            var msg = cur.getMessage();
            if (msg != null) {
                var lower = msg.toLowerCase(Locale.ROOT);
                for (var marker : markers) {
                    if (lower.contains(marker)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 带退避的可重试执行：1s→2s→4s 指数退避、每次退避在 [0, 指数基值] 内全随机（抖动，
     * 打破多线程同睡同醒的惊群）；每次尝试前排队获取全局并发闸门许可。
     * <p>
     * 两类错误可重试，退避路径相同但上限不同：
     * <ul>
     *   <li>限流（429/1305/并发/…）：最多 {@value #MAX_ATTEMPTS} 次尝试（免费模型限流窗口长）；</li>
     *   <li>瞬时服务端错误（5xx）：最多 {@value #TRANSIENT_MAX_ATTEMPTS} 次尝试（多伴随机体性故障，不烧太多步数预算）。</li>
     * </ul>
     * 其余错误（鉴权失败、参数非法等）不重试直接抛出，避免掩盖真实故障。
     * <p>
     * 手写循环而非 RetryTemplate：项目内嵌的 spring-retry 版本过老（无 withJitter），
     * 且循环便于逐次打印退避日志；调用方契约（RetryCallback）保持不变。
     *
     * @param caller 调用方标识（Agent 类名），用于日志定位
     * @param action LLM 调用动作
     */
    public static <T> T executeWithRetry(String caller, RetryCallback<T, RuntimeException> action) {
        RuntimeException last = null;
        for (int attempt = 1; ; attempt++) {
            acquireGate(caller);
            try {
                CALL_COUNT.incrementAndGet();
                return action.doWithRetry(new SimpleRetryContext(attempt - 1));
            } catch (RuntimeException e) {
                var rateLimit = isRateLimit(e);
                var maxAttempts = rateLimit ? MAX_ATTEMPTS : transientMaxAttempts;
                if (!rateLimit && !isTransient(e)) {
                    throw e; // 非限流、非瞬时错误不重试，避免掩盖真实故障
                }
                last = e;
                log.warn("[{}] {}，第 {} 次尝试失败: {}", caller, rateLimit ? "模型限流（429）" : "模型瞬时错误（5xx）",
                        attempt, e.getMessage());
                if (attempt < maxAttempts) {
                    var backoffMs = nextBackoffMs(attempt);
                    log.info("[{}] 第 {} 次尝试失败，{}ms 后重试", caller, attempt, backoffMs);
                    try {
                        Thread.sleep(backoffMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(caller + " 重试等待被中断", ie);
                    }
                } else {
                    throw e; // 该类错误的重试耗尽，原样抛出
                }
            } finally {
                // 每次尝试（含成功）后归还许可，重试间退避不占用并发额度
                llmGate.release();
            }
        }
    }

    /**
     * 指数退避基值 + 全抖动：返回 [0, min(initial * 2^(attempt-1), MAX_BACKOFF_MS)] 内的随机等待时长。
     * 全抖动让重发时刻随机散布，而不是所有线程同时退避、同时重发再次撞限流。
     */
    private static long nextBackoffMs(int attempt) {
        long base = Math.min(INITIAL_BACKOFF_MS * (1L << (attempt - 1)), MAX_BACKOFF_MS);
        return ThreadLocalRandom.current().nextLong(base + 1);
    }

    /** 轻量 RetryContext：仅提供调用方（ctx.getRetryCount()）可用的尝试序号，其余实现取 spring-retry 基类默认 */
    private static final class SimpleRetryContext extends RetryContextSupport {
        private final int retryCount;

        SimpleRetryContext(int retryCount) {
            super(null);
            this.retryCount = retryCount;
        }

        @Override
        public int getRetryCount() {
            return retryCount;
        }
    }

    /**
     * 排队获取全局并发许可（事前节流）：进程内同时发出的 LLM 请求不超过许可数，
     * 并行采集的多个 Researcher 在此排队错峰，而非同时打 API 触发 429。
     * 排队超过 {@value #GATE_ACQUIRE_TIMEOUT_SECONDS}s 视为系统级异常（防挂死）。
     */
    private static void acquireGate(String caller) {
        var start = System.nanoTime();
        try {
            if (!llmGate.tryAcquire(GATE_ACQUIRE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException(caller + " 等待LLM并发闸门许可超时(" + GATE_ACQUIRE_TIMEOUT_SECONDS + "s)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(caller + " 等待LLM并发闸门许可被中断", e);
        }
        var waitedMs = (System.nanoTime() - start) / 1_000_000;
        if (waitedMs > 100) {
            log.info("[{}] 排队等待LLM并发闸门 {}ms", caller, waitedMs);
        }
    }

    /**
     * 自上次调用以来新增的 LLM 调用次数（含重试），并清零计数。
     * 供任务完成日志统计单次任务的实际调用量（增量读，跨任务可用快照差值）。
     */
    public static long drainCallCount() {
        return CALL_COUNT.getAndSet(0);
    }

    private LLMCallRetry() {
    }
}
