package com.xtfcg.orchestraresearch.memory.api.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
/** 语义记忆自然键：scope + ownerKey + memoryKey。 */
public record MemoryKey(MemoryScope scope, String ownerKey, String memoryKey) {

    public boolean isValid() {
        return scope != null && ownerKey != null && !ownerKey.isBlank()
                && memoryKey != null && !memoryKey.isBlank();
    }
}
