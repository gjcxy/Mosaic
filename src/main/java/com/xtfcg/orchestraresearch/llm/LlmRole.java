package com.xtfcg.orchestraresearch.llm;

/**
 * LLM 调用角色：决定候选模型链与配置键。
 */
public enum LlmRole {

    MAIN_AGENT("main-agent"),
    PLAN_AGENT("plan-agent");

    private final String configKey;

    LlmRole(String configKey) {
        this.configKey = configKey;
    }

    public String configKey() {
        return configKey;
    }
}
