package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

@Data
public class SessionMemoryProperties {

    private int windowSize = 20;
    private int ttlHours = 168;
    private int maxTaskRefs = 10;
    private int summaryMaxChars = 2000;
    private int overflowMax = 40;
}
