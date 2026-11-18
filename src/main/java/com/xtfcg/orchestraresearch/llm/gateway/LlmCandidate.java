package com.xtfcg.orchestraresearch.llm.gateway;

import org.springframework.ai.chat.model.ChatModel;

/**
 * 路由中的单个候选模型。
 * <p>
 * {@code timeoutMs} 为流式调用的块间空闲超时；{@code <= 0} 表示不限制。
 */
public record LlmCandidate(
        String id,
        ChatModel model,
        boolean primary,
        boolean streamingCapable,
        long timeoutMs) {

    public LlmCandidate(String id, ChatModel model, boolean primary, boolean streamingCapable) {
        this(id, model, primary, streamingCapable, 60_000L);
    }
}
