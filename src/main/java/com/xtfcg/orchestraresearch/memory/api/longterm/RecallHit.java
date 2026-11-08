package com.xtfcg.orchestraresearch.memory.api.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 长期记忆召回命中：情景记忆的内容放在 value（取 summary 兜底）。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecallHit {

    private MemoryType type;
    private long id;
    private String memoryKey;
    private String value;
    private double score;
    private double confidence;
    private MemorySource source;
    private long updatedAt;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
}
