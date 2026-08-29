package com.xtfcg.orchestraresearch.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.retry.RetryCallback;
import org.springframework.retry.support.RetryTemplate;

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
 */
@Slf4j
public final class LLMCallRetry {

    private static final int MAX_ATTEMPTS = 4;
    private static final long INITIAL_BACKOFF_MS = 1000;
    private static final long MAX_BACKOFF_MS = 8000;

    /**
     * LLM 调用总次数计数（每次尝试 +1，含重试），供任务计时日志统计调用量
     */
    private static final AtomicLong CALL_COUNT = new AtomicLong(0);

    /**
     * 限流判定：异常链任一节点带 429 / code 1305 / 并发类提示即视为可重试限流，
     * 其他错误（鉴权失败、参数非法等）不重试直接抛出，避免掩盖真实故障。
     */
    private static boolean isRateLimit(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            var msg = cur.getMessage();
            if (msg != null && (msg.contains("429") || msg.contains("1305") || msg.contains("并发"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 带退避的限流重试执行：最多 {@value #MAX_ATTEMPTS} 次尝试，1s→2s→4s 指数退避；
     * 限流命中才重试，重试耗尽或非限流异常原样抛出。
     *
     * @param caller 调用方标识（Agent 类名），用于日志定位
     * @param action LLM 调用动作
     */
    public static <T> T executeWithRetry(String caller, RetryCallback<T, RuntimeException> action) {
        var template = RetryTemplate.builder()
                .maxAttempts(MAX_ATTEMPTS)
                .exponentialBackoff(INITIAL_BACKOFF_MS, 2, MAX_BACKOFF_MS)
                .retryOn(LLMCallRetry::isRateLimit)
                .build();
        return template.execute(ctx -> {
            try {
                CALL_COUNT.incrementAndGet();
                return action.doWithRetry(ctx);
            } catch (RuntimeException e) {
                if (isRateLimit(e)) {
                    log.warn("[{}] 模型限流（429），第 {} 次尝试失败，退避后重试: {}",
                            caller, ctx.getRetryCount() + 1, e.getMessage());
                }
                throw e;
            }
        });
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
