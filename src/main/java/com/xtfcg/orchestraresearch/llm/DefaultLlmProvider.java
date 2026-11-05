package com.xtfcg.orchestraresearch.llm;

import com.xtfcg.orchestraresearch.config.ModelConfig;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 默认实现：直接返回当前 Spring 注入的两个 ChatModel。
 * 网关开启时让位给 {@code GatewayLlmProvider}，同时作为 kill switch 的回退实现。
 */
@Component
@ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled",
        havingValue = "false", matchIfMissing = true)
public class DefaultLlmProvider implements LlmProvider {

    private final ChatModel mainAgentModel;
    private final ChatModel planModel;

    public DefaultLlmProvider(@Qualifier(ModelConfig.MAIN_AGENT) ChatModel mainAgentModel,
                              @Qualifier(ModelConfig.PLAN_AGENT) ChatModel planModel) {
        this.mainAgentModel = mainAgentModel;
        this.planModel = planModel;
    }

    @Override
    public ChatModel mainAgentModel() {
        return mainAgentModel;
    }

    @Override
    public ChatModel planModel() {
        return planModel;
    }
}
