package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

@Data
public class PromotionProperties {

    private boolean enabled = true;
    private double semanticMinConfidence = 0.8;
    private double episodicMinConfidence = 0.6;
    private double preferenceMinConfidence = 0.9;
}
