package com.xtfcg.orchestraresearch.config;

import cn.hutool.core.util.StrUtil;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 旧限流/重试配置（xtfcg.ai.llm.*）的兼容读取。
 * 配置能力已迁入 LLM 网关（xtfcg.ai.gateway.*），旧值不再生效，仅提示迁移。
 */
@Slf4j
@Configuration
public class LLMRateLimitConfig {

    @Value("${xtfcg.ai.llm.max-concurrency:}")
    private String legacyMaxConcurrency;

    @Value("${xtfcg.ai.llm.retry.transient-max-attempts:}")
    private String legacyTransientMaxAttempts;

    @PostConstruct
    public void warnLegacyConfig() {
        if (StrUtil.isNotBlank(legacyMaxConcurrency) || StrUtil.isNotBlank(legacyTransientMaxAttempts)) {
            log.warn("xtfcg.ai.llm.* 已废弃且不再生效，请迁移到 "
                    + "xtfcg.ai.gateway.bulkhead.max-concurrent-calls / xtfcg.ai.gateway.retry.*");
        }
    }
}
