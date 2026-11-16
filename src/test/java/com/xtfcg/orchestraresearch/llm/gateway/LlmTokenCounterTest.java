package com.xtfcg.orchestraresearch.llm.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.Usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 进程级 token 计数器：按调用累加 input/output，任务结束 drain 并清零。
 */
class LlmTokenCounterTest {

    @Test
    void accumulatesAndDrainsInputOutput() {
        var counter = new LlmTokenCounter();
        counter.add(usage(120, 30));
        counter.add(usage(80, 20));

        var tokens = counter.drain();

        assertThat(tokens.input()).isEqualTo(200);
        assertThat(tokens.output()).isEqualTo(50);
        assertThat(tokens.total()).isEqualTo(250);
        assertThat(counter.drain().total()).isZero();
    }

    @Test
    void nullUsageIsIgnored() {
        var counter = new LlmTokenCounter();
        counter.add(null);
        assertThat(counter.drain().total()).isZero();
    }

    private static Usage usage(int input, int output) {
        var usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(input);
        when(usage.getCompletionTokens()).thenReturn(output);
        return usage;
    }
}
