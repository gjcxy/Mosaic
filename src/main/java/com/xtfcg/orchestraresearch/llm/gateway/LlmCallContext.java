package com.xtfcg.orchestraresearch.llm.gateway;

/**
 * 一次任务的调用上下文快照：任务/用户元数据只进 Langfuse 与日志，不进 Micrometer 标签。
 * 各层用 {@code with*} 合并更新，未设置的字段保持原值。
 */
public record LlmCallContext(
        String sessionId,
        String userId,
        String taskId,
        String agent,
        String role,
        String candidate,
        int attempt,
        int maxAttempts,
        int retryCount,
        String fallbackFrom,
        String fallbackTo,
        String fallbackReason,
        String circuitState,
        String streamMode,
        LlmErrorKind errorKind) {

    public static LlmCallContext empty() {
        return new LlmCallContext(null, null, null, null, null, null,
                0, 0, 0, null, null, null, null, null, null);
    }

    public LlmCallContext withSession(String sessionId, String userId) {
        return new LlmCallContext(sessionId, userId, taskId, agent, role, candidate,
                attempt, maxAttempts, retryCount, fallbackFrom, fallbackTo, fallbackReason,
                circuitState, streamMode, errorKind);
    }

    public LlmCallContext withTask(String taskId, String agent) {
        return new LlmCallContext(sessionId, userId, taskId, agent, role, candidate,
                attempt, maxAttempts, retryCount, fallbackFrom, fallbackTo, fallbackReason,
                circuitState, streamMode, errorKind);
    }

    public LlmCallContext withAttempt(String role, String candidate, int attempt, int maxAttempts,
                                      int retryCount, String circuitState, String streamMode) {
        return new LlmCallContext(sessionId, userId, taskId, agent, role, candidate,
                attempt, maxAttempts, retryCount, fallbackFrom, fallbackTo, fallbackReason,
                circuitState, streamMode, errorKind);
    }

    public LlmCallContext withFailure(LlmErrorKind kind, int maxAttempts) {
        return new LlmCallContext(sessionId, userId, taskId, agent, role, candidate,
                attempt, maxAttempts, retryCount, fallbackFrom, fallbackTo, fallbackReason,
                circuitState, streamMode, kind);
    }

    public LlmCallContext withFallback(String from, String to, String reason) {
        return new LlmCallContext(sessionId, userId, taskId, agent, role, candidate,
                attempt, maxAttempts, retryCount, from, to, reason,
                circuitState, streamMode, errorKind);
    }
}
