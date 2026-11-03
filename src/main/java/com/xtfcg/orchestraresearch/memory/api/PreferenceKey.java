package com.xtfcg.orchestraresearch.memory.api;

/** 偏好自然键：scope + ownerKey + prefKey。 */
public record PreferenceKey(MemoryScope scope, String ownerKey, String prefKey) {

    public boolean isValid() {
        return scope != null && ownerKey != null && !ownerKey.isBlank()
                && prefKey != null && !prefKey.isBlank();
    }
}
