package com.xtfcg.orchestraresearch.llm.gateway;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 观测基础设施：ObservationRegistry 与两个过滤器。
 * 网关关闭时仍需注册，主模型才能带上 gen_ai.* 观测与 Langfuse 元数据。
 */
@Configuration
@EnableConfigurationProperties(LangfuseProperties.class)
public class LlmObservabilityConfig {

    /** 过滤器由 Spring Boot 的 ObservationRegistryPostProcessor 统一注册到 registry */
    @Bean
    @ConditionalOnMissingBean(ObservationRegistry.class)
    public ObservationRegistry observationRegistry() {
        return ObservationRegistry.create();
    }

    @Bean
    public LlmGatewayObservationFilter llmGatewayObservationFilter() {
        return new LlmGatewayObservationFilter();
    }

    @Bean
    public ChatModelCompletionContentObservationFilter chatModelCompletionContentObservationFilter(
            LangfuseProperties langfuseProperties) {
        return new ChatModelCompletionContentObservationFilter(langfuseProperties.isCaptureContent());
    }
}
