package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * 网关对外入口：所有 ChatClient 调用经此进入统一策略。
 */
public interface LlmGateway {

    /** Reactor Context 键：可选注册 {@link LlmStreamRetryListener} */
    String RETRY_LISTENER_KEY = "llm.gateway.streamRetryListener";

    ChatResponse call(LlmRole role, Prompt prompt);

    Flux<ChatResponse> stream(LlmRole role, Prompt prompt);
}
