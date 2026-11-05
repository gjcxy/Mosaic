package com.xtfcg.orchestraresearch.llm.gateway;

import org.springframework.ai.chat.model.ChatModel;

/**
 * 路由中的单个候选模型。
 */
public record LlmCandidate(
        String id,
        ChatModel model,
        boolean primary,
        boolean streamingCapable) {
}
