package com.xtfcg.orchestraresearch.memory.api.preference;

import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
/** 偏好自然键：scope + ownerKey + prefKey。 */
public record PreferenceKey(MemoryScope scope, String ownerKey, String prefKey) {

    public boolean isValid() {
        return scope != null && ownerKey != null && !ownerKey.isBlank()
                && prefKey != null && !prefKey.isBlank();
    }
}
