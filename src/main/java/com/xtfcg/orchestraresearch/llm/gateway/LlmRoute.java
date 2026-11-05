package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;

import java.util.List;

/**
 * 角色对应的有序候选链与终结降级策略。
 */
public record LlmRoute(
        LlmRole role,
        List<LlmCandidate> candidates,
        TerminalDegradation terminalDegradation) {
}
