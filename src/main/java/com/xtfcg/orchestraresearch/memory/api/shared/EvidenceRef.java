package com.xtfcg.orchestraresearch.memory.api.shared;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 指向一条证据的引用，带原文摘录与观测时间。 */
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
