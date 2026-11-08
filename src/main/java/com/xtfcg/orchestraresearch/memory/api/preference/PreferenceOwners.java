package com.xtfcg.orchestraresearch.memory.api.preference;

/** 偏好加载归属：会话 owner 与全局 owner 至少一个非空。 */
public record PreferenceOwners(String conversationOwner, String globalOwner) {

    public boolean hasAny() {
        return (conversationOwner != null && !conversationOwner.isBlank())
                || (globalOwner != null && !globalOwner.isBlank());
    }
}
