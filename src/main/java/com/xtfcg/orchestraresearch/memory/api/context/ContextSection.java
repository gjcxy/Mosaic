package com.xtfcg.orchestraresearch.memory.api.context;

/** 上下文区块类型，决定装配顺序与裁剪优先级。 */
public enum ContextSection {
    TASK, USER_PREFERENCES, RESUME_VIEW, WORKING_STATE,
    SESSION_SUMMARY, LONG_TERM_SEMANTIC, LONG_TERM_EPISODIC, RECENT_TURNS
}
