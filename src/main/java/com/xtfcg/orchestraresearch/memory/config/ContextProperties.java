package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

/** 上下文窗口预算与固定偏好段配置。 */
@Data
public class ContextProperties {

    private int tokenBudget = 6000;
    private int preferenceMaxItems = 30;
}
