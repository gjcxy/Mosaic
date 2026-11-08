package com.xtfcg.orchestraresearch.memory.api.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
/** 长期记忆引用：类型 + 主键。 */
public record MemoryRef(MemoryType type, long id) {

    public boolean isValid() {
        return type != null && id > 0;
    }
}
