package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * ChatModel 装饰器：绑定角色后全部委托给网关，Agent 无感知。
 */
public final class GatewayChatModel implements ChatModel {

    private final LlmRole role;
    private final LlmGateway gateway;
    private final ChatModel primary;

    public GatewayChatModel(LlmRole role, LlmGateway gateway, ChatModel primary) {
        this.role = role;
        this.gateway = gateway;
        this.primary = primary;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return gateway.call(role, prompt);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return gateway.stream(role, prompt);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return primary.getDefaultOptions();
    }
}
