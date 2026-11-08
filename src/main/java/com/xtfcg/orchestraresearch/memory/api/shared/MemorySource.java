package com.xtfcg.orchestraresearch.memory.api.shared;

/** 记忆来源及其可信度排序。 */
public enum MemorySource {

    USER_EXPLICIT(5),
    USER_CONFIRMED(5),
    VERIFIED_TOOL(4),
    REPORT_ARTIFACT(3),
    MODEL_INFERENCE(2),
    CHITCHAT(1),
    LEGACY(1);

    private final int rank;

    MemorySource(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }
}
