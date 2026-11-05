package com.xtfcg.orchestraresearch.llm.gateway;

/**
 * 单个候选的失败记录，供终结降级与诊断使用。
 */
public record LlmAttemptFailure(
        String candidateId,
        LlmErrorKind kind,
        int attempts,
        Throwable cause) {
}
