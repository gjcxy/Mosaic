package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * 网关条件装配：配置属性始终绑定，网关 Bean 仅在 enabled=true 时创建。
 */
@Configuration
@EnableConfigurationProperties(LlmGatewayProperties.class)
public class LlmGatewayConfig {

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmRetryPolicy llmRetryPolicy(LlmGatewayProperties properties) {
        return new LlmRetryPolicy(properties.getRetry());
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmBulkhead llmBulkhead(LlmGatewayProperties properties) {
        return new LlmBulkhead(properties.getBulkhead());
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmGateway llmGateway(@Qualifier(ModelConfig.MAIN_AGENT) ChatModel mainAgentModel,
                                 @Qualifier(ModelConfig.PLAN_AGENT) ChatModel planModel,
                                 LlmCallCounter callCounter,
                                 LlmCallLogger callLogger,
                                 LlmRetryPolicy retryPolicy,
                                 LlmBulkhead bulkhead) {
        var models = Map.of(
                LlmRole.MAIN_AGENT, mainAgentModel,
                LlmRole.PLAN_AGENT, planModel);
        return new DefaultLlmGateway(models, callCounter, callLogger, retryPolicy, bulkhead);
    }
}
