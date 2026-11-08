package com.xtfcg.orchestraresearch.memory.api.longterm;

/** 长期记忆写入结果枚举。 */
public enum WriteOutcome {
    INSERTED, UPDATED, DUPLICATE, REJECTED_CONFLICT, REJECTED_POLICY, FAILED
}
