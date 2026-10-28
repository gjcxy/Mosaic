package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvidenceRef {

    private EvidenceKind kind;
    private String ref;
    private String quote;
    private long observedAt;
}
