package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

@Data
public class WorkingMemoryProperties {

    private int partitionTtlHours = 24;
    private int maxPartitions = 50;
    private int maxToolResults = 20;
    private int maxFacts = 100;
    private int maxEntities = 50;
    private int summaryMaxChars = 2000;
}
