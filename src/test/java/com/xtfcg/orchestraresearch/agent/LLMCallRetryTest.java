package com.xtfcg.orchestraresearch.agent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LLMCallRetry 限流重试与并发闸门单元测试：
 * 1. 全局并发闸门：并发任务同时发出的请求数不超过许可数（事前节流，429 的治本方案）
 * 2. 限流判定兼容英文网关特征串（"Too Many Requests"/"rate limit"/"Retry-After"），
 *    非限流错误（鉴权失败）不误判
 */
class LLMCallRetryTest {

    @Test
    void gateCapsConcurrentLlCalls() throws Exception {
        LLMCallRetry.configureMaxConcurrency(2);
        try {
            var active = new AtomicInteger(0);
            var maxActive = new AtomicInteger(0);
            var done = new AtomicInteger(0);
            var tasks = new ArrayList<CompletableFuture<Void>>();
            for (int i = 0; i < 8; i++) {
                tasks.add(CompletableFuture.runAsync(() -> {
                    LLMCallRetry.executeWithRetry("gate-test", ctx -> {
                        int cur = active.incrementAndGet();
                        maxActive.accumulateAndGet(cur, Math::max);
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        active.decrementAndGet();
                        return "ok";
                    });
                    done.incrementAndGet();
                }));
            }
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).get(15, TimeUnit.SECONDS);

            // 8 个并发任务同时请求，同时进行中的调用数不得超过闸门许可数
            assertThat(maxActive.get()).isLessThanOrEqualTo(2);
            assertThat(done.get()).isEqualTo(8);
        } finally {
            LLMCallRetry.configureMaxConcurrency(2); // 恢复默认，避免污染其他测试
        }
    }

    @Test
    void englishRateLimitMessagesAreDetected() throws Exception {
        Method method = LLMCallRetry.class.getDeclaredMethod("isRateLimit", Throwable.class);
        method.setAccessible(true);

        // 限流特征串（中英文网关）应命中
        assertTrue((boolean) method.invoke(null, new RuntimeException("Too Many Requests")));
        assertTrue((boolean) method.invoke(null, new RuntimeException("rate limit exceeded, retry later")));
        assertTrue((boolean) method.invoke(null, new RuntimeException("Retry-After: 60")));
        assertTrue((boolean) method.invoke(null, new RuntimeException("当前模型并发比较高，请稍后重试")));

        // 非限流错误不应误判（否则会白白重试掩盖真实故障）
        assertFalse((boolean) method.invoke(null, new RuntimeException("invalid api key")));
        assertFalse((boolean) method.invoke(null, new RuntimeException("auth failed")));
    }
}
