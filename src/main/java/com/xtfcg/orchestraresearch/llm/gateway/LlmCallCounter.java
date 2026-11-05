package com.xtfcg.orchestraresearch.llm.gateway;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程级 LLM 调用计数（每次尝试 +1，含重试），供任务结束日志统计调用量。
 */
@Component
public class LlmCallCounter {

    private final AtomicLong count = new AtomicLong();

    public void increment() {
        count.incrementAndGet();
    }

    /** 返回自上次读取以来新增的调用次数，并清零 */
    public long drain() {
        return count.getAndSet(0);
    }
}
