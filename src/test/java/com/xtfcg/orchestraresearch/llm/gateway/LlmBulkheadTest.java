package com.xtfcg.orchestraresearch.llm.gateway;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmBulkheadTest {

    @Test
    void capsConcurrentCalls() throws Exception {
        var bulkhead = new LlmBulkhead(config(2, 30000));
        var active = new AtomicInteger();
        var maxActive = new AtomicInteger();
        var done = new AtomicInteger();
        var tasks = new ArrayList<CompletableFuture<Void>>();

        for (int i = 0; i < 8; i++) {
            tasks.add(CompletableFuture.runAsync(() -> {
                bulkhead.acquire();
                try {
                    int current = active.incrementAndGet();
                    maxActive.accumulateAndGet(current, Math::max);
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    active.decrementAndGet();
                } finally {
                    bulkhead.release();
                }
                done.incrementAndGet();
            }));
        }

        CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).get(15, TimeUnit.SECONDS);

        assertThat(maxActive.get()).isLessThanOrEqualTo(2);
        assertThat(done.get()).isEqualTo(8);
    }

    @Test
    void timeoutThrowsBusy() {
        var bulkhead = new LlmBulkhead(config(1, 100));
        bulkhead.acquire();
        try {
            assertThatThrownBy(bulkhead::acquire)
                    .isInstanceOfSatisfying(LlmGatewayException.class,
                            e -> assertThat(e.kind()).isEqualTo(LlmErrorKind.BUSY));
        } finally {
            bulkhead.release();
        }
    }

    @Test
    void releaseAllowsNextAcquire() {
        var bulkhead = new LlmBulkhead(config(1, 1000));

        bulkhead.acquire();
        bulkhead.release();
        bulkhead.acquire();
        bulkhead.release();
    }

    private static LlmGatewayProperties.Bulkhead config(int maxConcurrentCalls, long acquireTimeoutMs) {
        var config = new LlmGatewayProperties.Bulkhead();
        config.setMaxConcurrentCalls(maxConcurrentCalls);
        config.setAcquireTimeoutMs(acquireTimeoutMs);
        return config;
    }
}
