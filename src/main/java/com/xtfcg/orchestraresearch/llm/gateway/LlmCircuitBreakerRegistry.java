package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按 (角色, 候选) 管理熔断器：同角色不同候选、不同角色的状态互相隔离。
 */
public class LlmCircuitBreakerRegistry {

    private final LlmGatewayProperties.CircuitBreaker config;
    private final Clock clock;
    private final Map<String, LlmCircuitBreaker> breakers = new ConcurrentHashMap<>();

    public LlmCircuitBreakerRegistry(LlmGatewayProperties.CircuitBreaker config) {
        this(config, Clock.systemUTC());
    }

    public LlmCircuitBreakerRegistry(LlmGatewayProperties.CircuitBreaker config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    public LlmCircuitBreaker get(LlmRole role, String candidateId) {
        return breakers.computeIfAbsent(key(role, candidateId),
                ignored -> new InMemoryLlmCircuitBreaker(role, candidateId, config, clock));
    }

    static String key(LlmRole role, String candidateId) {
        return role.configKey() + ":" + candidateId;
    }
}
