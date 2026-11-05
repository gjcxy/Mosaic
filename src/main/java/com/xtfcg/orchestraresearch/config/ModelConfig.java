package com.xtfcg.orchestraresearch.config;

import com.xtfcg.orchestraresearch.llm.gateway.DeepSeekChatModelFactory;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * ModelConfig 是一个配置类，用于定义和创建不同的 ChatModel Bean。
 * 主要包括主Agent模型 (mainAgentModel) 和计划Agent模型 (planModel)。
 */
@Configuration
@RequiredArgsConstructor
public class ModelConfig {

    /**
     * 常量定义：
     * - MAIN_AGENT: 主Agent模型的 Bean 名称
     * - PLAN_AGENT: 计划Agent模型的 Bean 名称
     * - PLAN_AGENT_CLIENT: 绑定计划模型的 ChatClient Bean 名称
     * - MAIN_AGENT_MODEL_CONFIG: 主Agent模型配置的 Bean 名称
     */
    public static final String MAIN_AGENT = "mainAgentModel";
    public static final String PLAN_AGENT = "planModel";
    public static final String PLAN_AGENT_CLIENT = "planChatClient";
    public static final String MAIN_AGENT_MODEL_CONFIG = "mainAgentModelConfig";

    private final DeepSeekChatModelFactory chatModelFactory;

    /**
     * 创建主Agent模型 (mainAgentModel) 的 Bean。
     * 使用 mainAgentModelConfig() 方法提供的配置来构建模型。
     *
     * @return ChatModel 实例
     */
    @Bean
    @Primary
    public ChatModel mainAgentModel() {
        return buildByConfig(mainAgentModelConfig());
    }

    /**
     * 创建计划Agent模型 (planModel) 的 Bean。
     * 使用 planModelConfig() 方法提供的配置来构建模型。
     *
     * @return ChatModel 实例
     */
    @Bean
    public ChatModel planModel() {
        return buildByConfig(planModelConfig());
    }

    /**
     * 复用 {@link DeepSeekChatModelFactory}：主模型与网关备用候选共用构建逻辑与单次尝试重试策略。
     */
    private ChatModel buildByConfig(BaseModelConfig cfg) {
        return chatModelFactory.create(cfg.getBaseUrl(), cfg.getApiKey(),
                cfg.getModelName(), cfg.getCompletionsPath());
    }

    /**
     * 创建 planModel 的配置 Bean，使用前缀为 "plan-model" 的配置属性。
     *
     * @return BaseModelConfig 实例
     */
    @Bean
    @ConfigurationProperties(prefix = "plan-model")
    public BaseModelConfig planModelConfig() {
        return new BaseModelConfig();
    }

    /**
     * 创建 mainAgentModel 的配置 Bean，使用前缀为 "agent-model" 的配置属性。
     *
     * @return BaseModelConfig 实例
     */
    @Bean
    @ConfigurationProperties(prefix = "agent-model")
    public BaseModelConfig mainAgentModelConfig() {
        return new BaseModelConfig();
    }

    /**
     * BaseModelConfig 是一个内部静态类，用于封装模型的基本配置信息。
     * 包括基础 URL、API 密钥、模型名称、补全路径和是否启用流式响应。
     */
    @Data
    public static class BaseModelConfig {
        String baseUrl;         // 兼容 API 的基础 URL
        String apiKey;          // API 密钥
        String modelName;       // 模型名称
        String completionsPath; // 补全路径（可选）
        boolean stream;         // 是否启用流式响应
    }
}
