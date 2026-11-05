package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;

/**
 * 单次 LLM 调用的日志快照：字段多且含多个同类型字符串，用记录对象避免平铺参数错位。
 */
public record LlmCallLog(
        String callId,
        LlmRole role,
        String candidate,
        int attempt,
        boolean stream,
        long latencyMs,
        String outcome) {
}
