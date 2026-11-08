package com.xtfcg.orchestraresearch.memory.api.preference;

import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
/** 偏好管理查询：scope 可空，ownerKey 必填。 */
public record PreferenceQuery(MemoryScope scope, String ownerKey) {

    public boolean isValid() {
        return ownerKey != null && !ownerKey.isBlank();
    }
}
