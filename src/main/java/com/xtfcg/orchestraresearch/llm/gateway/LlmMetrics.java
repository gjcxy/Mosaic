package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.chat.metadata.Usage;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地 Micrometer 指标：标签只含 role / candidate / outcome / error_kind 等低基数字段，
 * taskId、userId、prompt 只进 Langfuse span 与日志。
 */
public class LlmMetrics {

    private final MeterRegistry registry;
    private final Set<String> boundCircuitStates = ConcurrentHashMap.newKeySet();

    public LlmMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void call(LlmRole role, String candidate, String outcome) {
        Counter.builder("llm.gateway.calls")
                .tag("role", role.configKey())
                .tag("candidate", candidate)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void retry(LlmRole role, String candidate, LlmErrorKind kind) {
        Counter.builder("llm.gateway.retries")
                .tag("role", role.configKey())
                .tag("candidate", candidate)
                .tag("error_kind", kind.name())
                .register(registry)
                .increment();
    }

    public void tokens(LlmRole role, String candidate, Usage usage) {
        if (usage == null) {
            return;
        }
        incrementTokens(role, candidate, "input", usage.getPromptTokens());
        incrementTokens(role, candidate, "output", usage.getCompletionTokens());
    }

    private void incrementTokens(LlmRole role, String candidate, String type, Integer value) {
        if (value == null || value <= 0) {
            return;
        }
        Counter.builder("llm.gateway.tokens")
                .tag("role", role.configKey())
                .tag("candidate", candidate)
                .tag("type", type)
                .register(registry)
                .increment(value);
    }

    public void fallback(LlmRole role, String from, String to) {
        Counter.builder("llm.gateway.fallbacks")
                .tag("role", role.configKey())
                .tag("from", from)
                .tag("to", to)
                .register(registry)
                .increment();
    }

    /** 每个 (角色, 候选) 注册一次；0=CLOSED、1=HALF_OPEN、2=OPEN */
    public void bindCircuitState(LlmRole role, String candidate, LlmCircuitBreaker breaker) {
        if (!boundCircuitStates.add(role.configKey() + ":" + candidate)) {
            return;
        }
        Gauge.builder("llm.gateway.circuit.state", breaker,
                        b -> b.state().ordinal())
                .tag("role", role.configKey())
                .tag("candidate", candidate)
                .register(registry);
    }
}
