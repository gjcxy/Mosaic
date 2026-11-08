package com.xtfcg.orchestraresearch.memory.api.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 长期记忆管理查询：type 为空表示语义+情景；PREFERENCE 不支持。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemoryQuery {

    private MemoryType type;
    private MemoryScope scope;
    private String ownerKey;
    private String memoryKey;
    private String keyword;
    @Builder.Default
    private int limit = 50;
    private int offset;
}
