package com.xtfcg.orchestraresearch.config;

import com.xtfcg.orchestraresearch.agent.LLMCallRetry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * LLM 调用全局限流闸门配置：
 * LLMCallRetry 是静态工具类（非 bean，无法 @Value 注入），此处把 yaml 的
 * xtfcg.ai.llm.max-concurrency 在启动期灌入其静态并发闸门。
 */
@Slf4j
@Configuration
public class LLMRateLimitConfig {

    @Value("${xtfcg.ai.llm.max-concurrency:2}")
    private int maxConcurrency;

    @PostConstruct
    public void configureGate() {
        LLMCallRetry.configureMaxConcurrency(this.maxConcurrency);
        log.info("LLM 调用全局并发闸门已配置: {} 个并发许可", this.maxConcurrency);
    }
}
