package com.xtfcg.orchestraresearch.config;

import com.xtfcg.orchestraresearch.agent.LLMCallRetry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * LLM 调用全局限流闸门配置：
 * LLMCallRetry 是静态工具类（非 bean，无法 @Value 注入），此处把 yaml 的
 * xtfcg.ai.llm.max-concurrency 与 retry.transient-max-attempts 在启动期灌入其静态配置。
 */
@Slf4j
@Configuration
public class LLMRateLimitConfig {

    @Value("${xtfcg.ai.llm.max-concurrency:2}")
    private int maxConcurrency;

    /** 瞬时错误（5xx）重试上限：1 次初始 + 该值次重试（限流重试次数不受此配置影响） */
    @Value("${xtfcg.ai.llm.retry.transient-max-attempts:2}")
    private int transientMaxAttempts;

    @PostConstruct
    public void configureGate() {
        LLMCallRetry.configureMaxConcurrency(this.maxConcurrency);
        LLMCallRetry.configureTransientMaxAttempts(this.transientMaxAttempts);
        log.info("LLM 调用全局并发闸门已配置: {} 个并发许可；瞬时错误(5xx)重试上限: {} 次",
                this.maxConcurrency, this.transientMaxAttempts);
    }
}
