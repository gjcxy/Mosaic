package com.xtfcg.orchestraresearch.memory.api.lifecycle;

/** 记忆会话启动请求：userId 可选。 */
public record SessionStartRequest(String conversationId, String userId, String userText) {
}
