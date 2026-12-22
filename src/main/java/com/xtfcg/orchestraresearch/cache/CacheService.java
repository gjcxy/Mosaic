package com.xtfcg.orchestraresearch.cache;

import cn.hutool.core.util.StrUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * 业务缓存基础设施：Redis 读写、TTL、值大小上限、损坏值处理与 fail-open。
 * <p>
 * 任何 Redis 异常只记录限频 WARN 并返回空/跳过写入，绝不向任务层抛异常；
 * 所有写入必须带 TTL。总开关或域开关关闭时直接走直通路径。
 */
@Slf4j
@Component
public class CacheService {

    private static final long WARN_INTERVAL_MS = 60_000L;

    private final StringRedisTemplate redis;
    private final CacheProperties properties;
    private final CacheMetrics metrics;
    private final AtomicLong lastWarnAt = new AtomicLong(0);

    public CacheService(StringRedisTemplate redis, CacheProperties properties, CacheMetrics metrics) {
        this.redis = redis;
        this.properties = properties;
        this.metrics = metrics;
    }

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    public boolean isEnabled(CacheDomain domain) {
        if (!properties.isEnabled() || domain == null) {
            return false;
        }
        var config = properties.domain(domain);
        return config != null && config.isEnabled();
    }

    public long ttlSeconds(CacheDomain domain) {
        if (domain == null) {
            return 0;
        }
        var config = properties.domain(domain);
        return config == null ? 0 : Math.max(0, config.getTtlSeconds());
    }

    /**
     * 读缓存并解析；未命中、解析失败或 Redis 异常均返回 null。
     * 解析失败/解析结果为 null 时删除该 key，避免损坏值反复命中。
     */
    public <T> T get(CacheDomain domain, String key, Function<String, T> parser) {
        if (!isEnabled(domain) || StrUtil.isBlank(key) || parser == null) {
            return null;
        }
        var domainKey = domain.configKey();
        var startedAt = System.nanoTime();
        String raw;
        try {
            raw = redis.opsForValue().get(key);
        } catch (Exception e) {
            warn("读取", domain, e);
            metrics.error(domainKey);
            metrics.latency(domainKey, "error", System.nanoTime() - startedAt);
            return null;
        }
        if (raw == null) {
            metrics.miss(domainKey);
            metrics.latency(domainKey, "miss", System.nanoTime() - startedAt);
            return null;
        }
        try {
            var parsed = parser.apply(raw);
            if (parsed == null) {
                safeDelete(key);
                metrics.error(domainKey);
                metrics.latency(domainKey, "error", System.nanoTime() - startedAt);
                return null;
            }
            metrics.hit(domainKey);
            metrics.latency(domainKey, "hit", System.nanoTime() - startedAt);
            return parsed;
        } catch (Exception e) {
            warn("解析", domain, e);
            safeDelete(key);
            metrics.error(domainKey);
            metrics.latency(domainKey, "error", System.nanoTime() - startedAt);
            return null;
        }
    }

    /**
     * 写缓存（TTL 取该域配置）；开关关闭、TTL 非法或值超过上限时跳过。
     */
    public void put(CacheDomain domain, String key, String value) {
        if (!isEnabled(domain) || StrUtil.isBlank(key) || value == null) {
            return;
        }
        var ttl = ttlSeconds(domain);
        if (ttl <= 0) {
            return;
        }
        var bytes = value.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > Math.max(1, properties.getMaxValueBytes())) {
            log.warn("缓存值超限已跳过 domain={} bytes={} limit={}",
                    domain.configKey(), bytes, properties.getMaxValueBytes());
            return;
        }
        try {
            redis.opsForValue().set(key, value, Duration.ofSeconds(ttl));
            metrics.put(domain.configKey(), "ok");
        } catch (Exception e) {
            warn("写入", domain, e);
            metrics.put(domain.configKey(), "error");
        }
    }

    public void delete(String key) {
        if (StrUtil.isBlank(key)) {
            return;
        }
        safeDelete(key);
    }

    /**
     * 整数自增（知识库版本号等）；关闭或失败返回 null。
     */
    public Long increment(String key) {
        if (!properties.isEnabled() || StrUtil.isBlank(key)) {
            return null;
        }
        try {
            return redis.opsForValue().increment(key);
        } catch (Exception e) {
            warn("自增", null, e);
            return null;
        }
    }

    /**
     * 读取整数值（如知识库版本号）；缺失、非法或失败返回 null（不计缓存命中指标）。
     */
    public Long readLong(String key) {
        if (!properties.isEnabled() || StrUtil.isBlank(key)) {
            return null;
        }
        try {
            var raw = redis.opsForValue().get(key);
            return raw == null ? null : Long.parseLong(raw.trim());
        } catch (Exception e) {
            warn("读取版本", null, e);
            return null;
        }
    }

    private void safeDelete(String key) {
        try {
            redis.delete(key);
        } catch (Exception e) {
            warn("删除", null, e);
        }
    }

    private void warn(String action, CacheDomain domain, Exception e) {
        var now = System.currentTimeMillis();
        var last = lastWarnAt.get();
        if (now - last >= WARN_INTERVAL_MS && lastWarnAt.compareAndSet(last, now)) {
            log.warn("缓存{}失败，降级直通 domain={}: {}",
                    action, domain == null ? "-" : domain.configKey(), e.getMessage());
        }
    }
}
