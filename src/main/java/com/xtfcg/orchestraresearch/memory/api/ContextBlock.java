package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextBlock {

    private ContextSection section;
    private int priority;
    private String content;
    private Provenance provenance;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Provenance {
        private String layer;
        private String id;
        private Double score;
        private Long timestamp;
        private String source;
    }
}
