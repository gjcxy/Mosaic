package com.xtfcg.orchestraresearch.memory.api.context;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 上下文窗口中的一个区块，带优先级与来源信息。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextBlock {

    private ContextSection section;
    private int priority;
    private String content;
    private Provenance provenance;

    /** 区块来源信息，便于日志与调试。 */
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
