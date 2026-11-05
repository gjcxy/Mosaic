package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.agent.TaskCancelledException;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 全局并发闸门：替代 {@code LLMCallRetry} 的静态 Semaphore。
 * 每次实际候选调用前获取许可、调用结束（含异常）后释放；重试退避期间不占许可。
 */
public class LlmBulkhead {

    private final Semaphore permits;
    private final long acquireTimeoutMs;

    public LlmBulkhead(LlmGatewayProperties.Bulkhead config) {
        this.permits = new Semaphore(Math.max(1, config.getMaxConcurrentCalls()), true);
        this.acquireTimeoutMs = config.getAcquireTimeoutMs();
    }

    /** 获取许可；等待超时抛 BUSY（全局资源问题，换模型无意义） */
    public void acquire() {
        try {
            if (!permits.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS)) {
                throw new LlmGatewayException(LlmErrorKind.BUSY,
                        "等待 LLM 并发闸门许可超时(" + acquireTimeoutMs + "ms)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TaskCancelledException("等待 LLM 并发闸门许可被中断", e);
        }
    }

    public void release() {
        permits.release();
    }
}
