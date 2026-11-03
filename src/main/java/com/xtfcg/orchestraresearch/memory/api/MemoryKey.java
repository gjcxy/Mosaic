package com.xtfcg.orchestraresearch.memory.api;

/** 语义记忆自然键：scope + ownerKey + memoryKey。 */
public record MemoryKey(MemoryScope scope, String ownerKey, String memoryKey) {

    public boolean isValid() {
        return scope != null && ownerKey != null && !ownerKey.isBlank()
                && memoryKey != null && !memoryKey.isBlank();
    }
}
