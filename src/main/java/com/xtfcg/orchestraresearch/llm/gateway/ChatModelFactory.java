package com.xtfcg.orchestraresearch.llm.gateway;

import org.springframework.ai.chat.model.ChatModel;

import java.util.Optional;

/**
 * 候选模型工厂：按候选配置构建 ChatModel。
 * 连接参数不全的备用候选告警后返回 empty，由路由装配跳过，不阻断应用启动。
 */
public interface ChatModelFactory {

    Optional<ChatModel> create(LlmCandidateProperties candidate);
}
