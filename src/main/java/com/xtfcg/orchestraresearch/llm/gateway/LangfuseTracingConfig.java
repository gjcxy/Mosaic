package com.xtfcg.orchestraresearch.llm.gateway;

import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/**
 * Langfuse OTLP HTTP exporter：Langfuse 只支持 HTTP/protobuf，
 * 鉴权为 Basic base64(publicKey:secretKey)；缺任一 key 时关闭导出，应用照常启动。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(LangfuseProperties.class)
@ConditionalOnProperty(prefix = "langfuse", name = "enabled", havingValue = "true", matchIfMissing = true)
public class LangfuseTracingConfig {

    private final LangfuseProperties properties;

    public LangfuseTracingConfig(LangfuseProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    void warnIfKeysMissing() {
        if (!hasKeys()) {
            log.warn("Langfuse public-key / secret-key 未配置，OTLP exporter 关闭（任务不受影响）");
        }
    }

    @Bean
    @ConditionalOnExpression("'${langfuse.public-key:}' != '' and '${langfuse.secret-key:}' != ''")
    public OtlpHttpSpanExporter langfuseSpanExporter() {
        return OtlpHttpSpanExporter.builder()
                .setEndpoint(tracesEndpoint(properties.getHost()))
                .setTimeout(Duration.ofSeconds(10))
                .addHeader("Authorization", "Basic "
                        + basicAuth(properties.getPublicKey(), properties.getSecretKey()))
                .addHeader("x-langfuse-ingestion-version", "4")
                .build();
    }

    static String basicAuth(String publicKey, String secretKey) {
        return Base64.getEncoder().encodeToString(
                (publicKey + ":" + secretKey).getBytes(StandardCharsets.UTF_8));
    }

    static String tracesEndpoint(String host) {
        var base = StringUtils.trimTrailingCharacter(host, '/');
        return base + "/api/public/otel/v1/traces";
    }

    private boolean hasKeys() {
        return StringUtils.hasText(properties.getPublicKey())
                && StringUtils.hasText(properties.getSecretKey());
    }
}
