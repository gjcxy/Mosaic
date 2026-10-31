package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.SessionState;

/**
 * 准入裁决：纯规则、确定性，不调用 LLM。
 */
public interface AdmissionService {

    AdmissionDecision evaluate(MemoryCandidate candidate, SessionState session);
}
