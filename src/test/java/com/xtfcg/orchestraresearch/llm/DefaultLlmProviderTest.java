package com.xtfcg.orchestraresearch.llm;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DefaultLlmProviderTest {

    @Test
    void returnsInjectedModels() {
        ChatModel main = mock(ChatModel.class);
        ChatModel plan = mock(ChatModel.class);

        LlmProvider provider = new DefaultLlmProvider(main, plan);

        assertThat(provider.mainAgentModel()).isSameAs(main);
        assertThat(provider.planModel()).isSameAs(plan);
    }
}
