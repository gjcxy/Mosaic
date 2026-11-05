package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.config.AiConfig;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.llm.DefaultLlmProvider;
import com.xtfcg.orchestraresearch.llm.LlmProvider;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GatewayLlmProviderTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(StubModels.class, LlmGatewayConfig.class,
                    DeepSeekChatModelFactory.class, LlmCallCounter.class, LlmCallLogger.class,
                    DefaultLlmProvider.class, GatewayLlmProvider.class);

    @Test
    void usesDefaultProviderWhenGatewayDisabled() {
        runner.run(ctx -> {
            assertThat(ctx.getBeansOfType(LlmProvider.class)).hasSize(1);
            assertThat(ctx.getBean(LlmProvider.class)).isInstanceOf(DefaultLlmProvider.class);
            assertThat(ctx).doesNotHaveBean(LlmGateway.class);
        });
    }

    @Test
    void usesGatewayProviderWhenEnabled() {
        runner.withPropertyValues("xtfcg.ai.gateway.enabled=true").run(ctx -> {
            assertThat(ctx.getBeansOfType(LlmProvider.class)).hasSize(1);
            var provider = ctx.getBean(LlmProvider.class);
            assertThat(provider).isInstanceOf(GatewayLlmProvider.class);
            assertThat(provider.mainAgentModel()).isInstanceOf(GatewayChatModel.class);
            assertThat(provider.planModel()).isInstanceOf(GatewayChatModel.class);
        });
    }

    @Test
    void gatewayProviderDelegatesToUnderlyingModel() {
        runner.withPropertyValues("xtfcg.ai.gateway.enabled=true").run(ctx -> {
            var response = mock(ChatResponse.class);
            ChatModel mainAgentModel = ctx.getBean(ModelConfig.MAIN_AGENT, ChatModel.class);
            when(mainAgentModel.call(any(Prompt.class))).thenReturn(response);

            var provider = ctx.getBean(LlmProvider.class);

            assertThat(provider.mainAgentModel().call(new Prompt("hi"))).isSameAs(response);
        });
    }

    @Test
    void aiConfigChatClientsRouteThroughGatewayWhenEnabled() {
        runner.withUserConfiguration(AiConfig.class)
                .withPropertyValues("xtfcg.ai.gateway.enabled=true")
                .run(ctx -> {
                    var response = new ChatResponse(
                            java.util.List.of(new Generation(new AssistantMessage("ok"))));
                    ChatModel mainAgentModel = ctx.getBean(ModelConfig.MAIN_AGENT, ChatModel.class);
                    ChatModel planModel = ctx.getBean(ModelConfig.PLAN_AGENT, ChatModel.class);
                    when(mainAgentModel.call(any(Prompt.class))).thenReturn(response);
                    when(planModel.call(any(Prompt.class))).thenReturn(response);

                    assertThat(ctx.getBean("chatClient", ChatClient.class).prompt("hi")
                            .call().chatResponse()).isSameAs(response);
                    assertThat(ctx.getBean(ModelConfig.PLAN_AGENT_CLIENT, ChatClient.class)
                            .prompt("plan").call().chatResponse()).isSameAs(response);
                });
    }

    @Configuration
    static class StubModels {

        @Bean(ModelConfig.MAIN_AGENT)
        ChatModel mainAgentModel() {
            return mock(ChatModel.class);
        }

        @Bean(ModelConfig.PLAN_AGENT)
        ChatModel planModel() {
            return mock(ChatModel.class);
        }

        @Bean
        ObservationRegistry observationRegistry() {
            return ObservationRegistry.NOOP;
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }
}
