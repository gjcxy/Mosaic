package com.xtfcg.orchestraresearch.llm.gateway;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.llm.LlmRole;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 网关条件装配：配置属性始终绑定，网关 Bean 仅在 enabled=true 时创建；启动期校验路由配置。
 */
@Configuration
@EnableConfigurationProperties(LlmGatewayProperties.class)
public class LlmGatewayConfig {

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmRetryPolicy llmRetryPolicy(LlmGatewayProperties properties) {
        return new LlmRetryPolicy(properties.getRetry());
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmBulkhead llmBulkhead(LlmGatewayProperties properties) {
        return new LlmBulkhead(properties.getBulkhead());
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmCircuitBreakerRegistry llmCircuitBreakerRegistry(LlmGatewayProperties properties) {
        return new LlmCircuitBreakerRegistry(properties.getCircuitBreaker());
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public Map<LlmRole, LlmRoute> llmRoutes(LlmGatewayProperties properties,
                                            ChatModelFactory chatModelFactory,
                                            @Qualifier(ModelConfig.MAIN_AGENT) ChatModel mainAgentModel,
                                            @Qualifier(ModelConfig.PLAN_AGENT) ChatModel planModel) {
        var routes = new EnumMap<LlmRole, LlmRoute>(LlmRole.class);
        routes.put(LlmRole.MAIN_AGENT,
                buildRoute(LlmRole.MAIN_AGENT, mainAgentModel, properties, chatModelFactory));
        routes.put(LlmRole.PLAN_AGENT,
                buildRoute(LlmRole.PLAN_AGENT, planModel, properties, chatModelFactory));
        return routes;
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmMetrics llmMetrics(MeterRegistry meterRegistry) {
        return new LlmMetrics(meterRegistry);
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmGateway llmGateway(@Qualifier("llmRoutes") Map<LlmRole, LlmRoute> routes,
                                 LlmCallCounter callCounter,
                                 LlmCallLogger callLogger,
                                 LlmRetryPolicy retryPolicy,
                                 LlmBulkhead bulkhead,
                                 LlmCircuitBreakerRegistry circuitBreakers,
                                 LlmMetrics metrics,
                                 LlmTokenCounter tokenCounter) {
        return new DefaultLlmGateway(routes, callCounter, callLogger, retryPolicy, bulkhead,
                circuitBreakers, metrics, tokenCounter);
    }

    @Bean
    @ConditionalOnProperty(prefix = "xtfcg.ai.gateway", name = "enabled", havingValue = "true")
    public LlmGatewayHealthIndicator llmGatewayHealthIndicator(
            @Qualifier("llmRoutes") Map<LlmRole, LlmRoute> routes,
            LlmCircuitBreakerRegistry circuitBreakers) {
        return new LlmGatewayHealthIndicator(routes, circuitBreakers);
    }

    private static LlmRoute buildRoute(LlmRole role,
                                       ChatModel primaryModel,
                                       LlmGatewayProperties properties,
                                       ChatModelFactory chatModelFactory) {
        var roleConfig = properties.getRoles().get(role.configKey());
        if (roleConfig == null) {
            // 未配置的角色只跑主候选，不阻断启动
            return new LlmRoute(role,
                    List.of(new LlmCandidate("primary", primaryModel, true, true)),
                    TerminalDegradation.fail());
        }

        var candidates = new ArrayList<LlmCandidate>();
        var ids = new HashSet<String>();
        var configured = roleConfig.getCandidates() == null
                ? List.<LlmCandidateProperties>of()
                : roleConfig.getCandidates();
        for (var candidate : configured) {
            if (StrUtil.isBlank(candidate.getId())) {
                throw new IllegalStateException("LLM 角色 " + role.configKey() + " 的候选缺少 id");
            }
            if (!ids.add(candidate.getId())) {
                throw new IllegalStateException(
                        "LLM 角色 " + role.configKey() + " 的候选 id 重复: " + candidate.getId());
            }
            if (candidate.isPrimary()) {
                candidates.add(new LlmCandidate(candidate.getId(), primaryModel, true, true,
                        candidate.getTimeoutMs()));
            } else {
                chatModelFactory.create(candidate).ifPresent(model ->
                        candidates.add(new LlmCandidate(candidate.getId(), model, false, candidate.isStream(),
                                candidate.getTimeoutMs())));
            }
        }
        if (candidates.isEmpty()) {
            throw new IllegalStateException("LLM 角色 " + role.configKey() + " 没有可用候选");
        }
        return new LlmRoute(role, List.copyOf(candidates),
                terminalDegradation(role, roleConfig.getTerminalDegradation()));
    }

    private static TerminalDegradation terminalDegradation(LlmRole role, String value) {
        var strategy = value == null ? "FAIL" : value;
        return switch (strategy) {
            case "FAIL" -> TerminalDegradation.fail();
            case "EMPTY" -> TerminalDegradation.empty();
            default -> throw new IllegalStateException(
                    "LLM 角色 " + role.configKey() + " 的 terminal-degradation 非法: " + strategy);
        };
    }
}
