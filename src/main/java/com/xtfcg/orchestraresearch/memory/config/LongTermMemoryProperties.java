package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

/** 长期记忆读写与保留期配置（继承现有 long-term 块的 enabled/min-score/max-summary-chars）。 */
@Data
public class LongTermMemoryProperties {

    private boolean enabled = true;
    private int recallTopK = 5;
    private double minScore = 0.55;
    private int maxSummaryChars = 800;
    private int episodicRetentionDays = 180;
    private int auditRetentionDays = 365;
}
