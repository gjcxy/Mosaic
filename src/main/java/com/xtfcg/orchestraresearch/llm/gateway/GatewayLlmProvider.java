package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.llm.LlmProvider;
import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 网关开启时的模型提供者：把主模型/计划模型包装成 {@link GatewayChatModel}，
 * AiConfig 拿到的 ChatClient 自然经过网关。
 */
@Component
@ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
public class GatewayLlmProvider implements LlmProvider {

    private final ChatModel mainAgentModel;
    private final ChatModel planModel;

    public GatewayLlmProvider(LlmGateway gateway,
                              @Qualifier(ModelConfig.MAIN_AGENT) ChatModel mainAgentModel,
                              @Qualifier(ModelConfig.PLAN_AGENT) ChatModel planModel) {
        this.mainAgentModel = new GatewayChatModel(LlmRole.MAIN_AGENT, gateway, mainAgentModel);
        this.planModel = new GatewayChatModel(LlmRole.PLAN_AGENT, gateway, planModel);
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
