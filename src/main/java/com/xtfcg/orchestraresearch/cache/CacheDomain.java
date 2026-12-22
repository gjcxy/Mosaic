package com.xtfcg.orchestraresearch.cache;

/**
 * 业务缓存域：对应 xtfcg.cache.* 下的配置分组与指标 domain 标签。
 */
public enum CacheDomain {

    RAG("rag"),
    EMBEDDING("embedding"),
    SEARCH("search"),
    REWRITE("rewrite");

    private final String configKey;

    CacheDomain(String configKey) {
        this.configKey = configKey;
    }

    public String configKey() {
        return configKey;
    }
}
