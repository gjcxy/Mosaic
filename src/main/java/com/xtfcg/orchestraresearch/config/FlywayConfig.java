package com.xtfcg.orchestraresearch.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Flyway 迁移失败只告警不阻断启动；记忆表缺失由 Store 健康检查降级。
 */
@Slf4j
@Configuration
public class FlywayConfig {

    @Bean
    public FlywayMigrationStrategy degradeOnMigrationFailure() {
        return flyway -> {
            try {
                flyway.migrate();
            } catch (RuntimeException e) {
                log.warn("Flyway 迁移失败，应用继续启动（记忆功能将降级）: {}", e.getMessage());
            }
        };
    }
}
