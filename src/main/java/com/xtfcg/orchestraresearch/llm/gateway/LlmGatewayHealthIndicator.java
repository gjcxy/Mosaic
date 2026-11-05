package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网关健康检查：全部候选 CLOSED → UP；存在 OPEN 但仍有可用候选 → DEGRADED；
 * 某角色全部候选 OPEN → DOWN。
 */
public class LlmGatewayHealthIndicator implements HealthIndicator {

    private final Map<LlmRole, LlmRoute> routes;
    private final LlmCircuitBreakerRegistry circuitBreakers;

    public LlmGatewayHealthIndicator(Map<LlmRole, LlmRoute> routes,
                                     LlmCircuitBreakerRegistry circuitBreakers) {
        this.routes = routes;
        this.circuitBreakers = circuitBreakers;
    }

    @Override
    public Health health() {
        var details = new LinkedHashMap<String, Object>();
        boolean anyOpen = false;
        boolean anyRoleDown = false;

        for (var route : routes.values()) {
            List<Map<String, Object>> candidates = new ArrayList<>();
            int openCount = 0;
            for (var candidate : route.candidates()) {
                var breaker = circuitBreakers.get(route.role(), candidate.id());
                var state = breaker.state();
                if (state == LlmCircuitBreaker.State.OPEN) {
                    openCount++;
                    anyOpen = true;
                }
                var candidateDetail = new LinkedHashMap<String, Object>();
                candidateDetail.put("id", candidate.id());
                candidateDetail.put("state", state.name());
                candidateDetail.put("openUntilEpochMs", breaker.openUntilEpochMs());
                candidateDetail.put("lastFailure", breaker.lastFailure());
                candidates.add(candidateDetail);
            }
            if (!route.candidates().isEmpty() && openCount == route.candidates().size()) {
                anyRoleDown = true;
            }
            details.put(route.role().configKey(), candidates);
        }

        if (anyRoleDown) {
            return Health.down().withDetails(details).build();
        }
        if (anyOpen) {
            return Health.status("DEGRADED").withDetails(details).build();
        }
        return Health.up().withDetails(details).build();
    }
}
