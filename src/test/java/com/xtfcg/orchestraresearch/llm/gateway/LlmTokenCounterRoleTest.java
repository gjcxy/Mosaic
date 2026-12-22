package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.Usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * token 计数按 LLM 角色（main-agent / plan-agent）拆分，总计仍保持原语义。
 */
class LlmTokenCounterRoleTest {

    @Test
    void groupsTokensByRoleAndResetsOnDrain() {
        var counter = new LlmTokenCounter();
        counter.add(LlmRole.MAIN_AGENT, usage(100, 20));
        counter.add(LlmRole.PLAN_AGENT, usage(40, 10));
        counter.add(LlmRole.PLAN_AGENT, usage(60, 5));

        var tokens = counter.drain();

        assertThat(tokens.input()).isEqualTo(200);
        assertThat(tokens.output()).isEqualTo(35);
        assertThat(tokens.total()).isEqualTo(235);
        assertThat(tokens.byRole().get("main-agent").input()).isEqualTo(100);
        assertThat(tokens.byRole().get("main-agent").output()).isEqualTo(20);
        assertThat(tokens.byRole().get("plan-agent").input()).isEqualTo(100);
        assertThat(tokens.byRole().get("plan-agent").output()).isEqualTo(15);
        assertThat(tokens.byRoleSummary()).contains("main-agent=in:100,out:20")
                .contains("plan-agent=in:100,out:15");
        assertThat(counter.drain().byRole()).isEmpty();
    }

    @Test
    void nullRoleStillAccumulatesTotals() {
        var counter = new LlmTokenCounter();
        counter.add(usage(7, 3));

        var tokens = counter.drain();

        assertThat(tokens.input()).isEqualTo(7);
        assertThat(tokens.output()).isEqualTo(3);
        assertThat(tokens.byRole()).isEmpty();
        assertThat(tokens.byRoleSummary()).isEqualTo("-");
    }

    private static Usage usage(int input, int output) {
        var usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(input);
        when(usage.getCompletionTokens()).thenReturn(output);
        return usage;
    }
}
