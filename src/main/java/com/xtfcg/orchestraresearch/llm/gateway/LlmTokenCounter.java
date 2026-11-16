package com.xtfcg.orchestraresearch.llm.gateway;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程级 token 计数（含重试/降级尝试）；任务结束时 drain 并清零。
 */
@Component
public class LlmTokenCounter {

    private final AtomicLong input = new AtomicLong();
    private final AtomicLong output = new AtomicLong();

    public void add(Usage usage) {
        if (usage == null) {
            return;
        }
        addNonNegative(this.input, usage.getPromptTokens());
        addNonNegative(this.output, usage.getCompletionTokens());
    }

    public Tokens drain() {
        return new Tokens(this.input.getAndSet(0), this.output.getAndSet(0));
    }

    private static void addNonNegative(AtomicLong target, Integer value) {
        if (value != null && value > 0) {
            target.addAndGet(value);
        }
    }

    public record Tokens(long input, long output) {
        public long total() {
            return input + output;
        }
    }
}
