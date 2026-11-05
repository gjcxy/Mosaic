package com.xtfcg.orchestraresearch.llm.gateway;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LLM 网关配置：{@code xtfcg.ai.gateway.*}。
 * <p>
 * 默认值即线上基线；{@code enabled=false} 时网关不装配，回退到原 {@code DefaultLlmProvider} 行为。
 */
@Data
@ConfigurationProperties(prefix = "xtfcg.ai.gateway")
public class LlmGatewayProperties {

    private boolean enabled;
    private Bulkhead bulkhead = new Bulkhead();
    private Retry retry = new Retry();
    private CircuitBreaker circuitBreaker = new CircuitBreaker();
    /** 角色配置键 → 路由；键为 main-agent / plan-agent，与 LlmRole.configKey() 对应 */
    private Map<String, Role> roles = new LinkedHashMap<>();

    @Data
    public static class Bulkhead {
        private int maxConcurrentCalls = 2;
        private long acquireTimeoutMs = 30000;
    }

    @Data
    public static class Retry {
        private int rateLimitMaxAttempts = 6;
        private int transientMaxAttempts = 3;
        private int timeoutMaxAttempts = 3;
        private int unknownMaxAttempts = 2;
        private long initialBackoffMs = 1000;
        private long maxBackoffMs = 20000;
        private boolean jitter = true;
        private boolean honorRetryAfter = true;
        private Budget budget = new Budget();
    }

    @Data
    public static class Budget {
        private boolean enabled = true;
        private int permitsPerMinute = 60;
    }

    @Data
    public static class CircuitBreaker {
        private int slidingWindowSize = 20;
        private int minimumCalls = 5;
        private double failureRateThreshold = 0.5;
        private int openSeconds = 30;
        private int halfOpenPermits = 1;
    }

    @Data
    public static class Role {
        private List<LlmCandidateProperties> candidates = new ArrayList<>();
        /** 终结降级策略：FAIL 抛异常 / EMPTY 返回空响应 */
        private String terminalDegradation = "FAIL";
    }
}
