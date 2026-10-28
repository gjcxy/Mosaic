package com.xtfcg.orchestraresearch.llm;

import org.springframework.ai.chat.model.ChatModel;

/**
 * ChatModel 获取接缝：未来网关层只替换实现，AiConfig 与 Agent 不变。
 */
public interface LlmProvider {

    ChatModel mainAgentModel();

    ChatModel planModel();
}
