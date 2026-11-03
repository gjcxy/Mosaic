package com.xtfcg.orchestraresearch.memory.api;

/** 偏好加载请求：userId 可选。 */
public record PreferenceLoadRequest(String conversationId, String userId) {
}
