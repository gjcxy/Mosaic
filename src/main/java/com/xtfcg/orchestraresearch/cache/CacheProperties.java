package com.xtfcg.orchestraresearch.cache;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 业务缓存配置：{@code xtfcg.cache.*}。
 * <p>
 * 默认关闭（enabled=false），灰度验证后再开启；各域可单独关闭并配置 TTL。
 */
@Data
@Component
@ConfigurationProperties(prefix = "xtfcg.cache")
public class CacheProperties {

    /** 总开关：false 时所有缓存走直通，不读不写 Redis */
    private boolean enabled = false;
    /** Key 前缀，与记忆键 MEM:* 隔离 */
    private String keyPrefix = "CACHE";
    /** 单个缓存值最大字节数，超限不写入 */
    private int maxValueBytes = 65536;

    private Domain rag = new Domain(true, 86400);
    private Domain embedding = new Domain(true, 604800);
    private Domain search = new Domain(true, 21600);
    private Domain rewrite = new Domain(false, 86400);

    public Domain domain(CacheDomain cacheDomain) {
        if (cacheDomain == null) {
            return null;
        }
        return switch (cacheDomain) {
            case RAG -> rag;
            case EMBEDDING -> embedding;
            case SEARCH -> search;
            case REWRITE -> rewrite;
        };
    }

    @Data
    public static class Domain {
        private boolean enabled = true;
        private long ttlSeconds = 3600;

        public Domain() {
        }

        public Domain(boolean enabled, long ttlSeconds) {
            this.enabled = enabled;
            this.ttlSeconds = ttlSeconds;
        }
    }
}
