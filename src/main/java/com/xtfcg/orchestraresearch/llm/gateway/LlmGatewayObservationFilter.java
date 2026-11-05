package com.xtfcg.orchestraresearch.llm.gateway;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;

/**
 * 把调用上下文的 Langfuse 会话标识与网关元数据写到 Observation 上；
 * 这些是高基数属性，只给追踪系统，不进 Micrometer 指标标签。
 */
public class LlmGatewayObservationFilter implements ObservationFilter {

    @Override
    public Observation.Context map(Observation.Context context) {
        var call = LlmCallContextHolder.current();
        put(context, "langfuse.session.id", call.sessionId());
        put(context, "langfuse.user.id", call.userId());
        put(context, "langfuse.trace.name", call.sessionId() == null ? null : "research-task");
        put(context, "llm.gateway.task_id", call.taskId());
        put(context, "llm.gateway.agent", call.agent());
        put(context, "llm.gateway.role", call.role());
        put(context, "llm.gateway.candidate", call.candidate());
        put(context, "llm.gateway.attempt", call.attempt());
        put(context, "llm.gateway.max_attempts", call.maxAttempts());
        put(context, "llm.gateway.retry_count", call.retryCount());
        put(context, "llm.gateway.fallback_from", call.fallbackFrom());
        put(context, "llm.gateway.fallback_to", call.fallbackTo());
        put(context, "llm.gateway.fallback_reason", call.fallbackReason());
        put(context, "llm.gateway.circuit_state", call.circuitState());
        put(context, "llm.gateway.stream_mode", call.streamMode());
        put(context, "llm.gateway.error_kind", call.errorKind() == null ? null : call.errorKind().name());
        return context;
    }

    private static void put(Observation.Context context, String key, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof Number number && number.longValue() <= 0) {
            return;
        }
        context.addHighCardinalityKeyValue(KeyValue.of(key, value.toString()));
    }
}
