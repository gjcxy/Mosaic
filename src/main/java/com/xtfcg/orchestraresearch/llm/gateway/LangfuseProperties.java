package com.xtfcg.orchestraresearch.llm.gateway;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Langfuse OTLP 接入配置；public-key 与 secret-key 缺任一即不创建 exporter。
 */
@Data
@ConfigurationProperties(prefix = "langfuse")
public class LangfuseProperties {

    private boolean enabled = true;
    private String host = "https://cloud.langfuse.com";
    private String publicKey;
    private String secretKey;
    private boolean captureContent = true;
}
