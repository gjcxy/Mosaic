package com.xtfcg.orchestraresearch.cache;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 缓存低基数指标：按域记录 hit/miss/error 次数、put 结果与读取耗时；
 * 标签只含 domain/result 等枚举值，不含 query 或 key。
 */
@Component
public class CacheMetrics {

    private final MeterRegistry registry;

    public CacheMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void hit(String domain) {
        gets(domain, "hit");
    }

    public void miss(String domain) {
        gets(domain, "miss");
    }

    public void error(String domain) {
        gets(domain, "error");
    }

    public void put(String domain, String outcome) {
        Counter.builder("cache.puts")
                .tag("domain", domain)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public void latency(String domain, String result, long nanos) {
        Timer.builder("cache.get.latency")
                .tag("domain", domain)
                .tag("result", result)
                .register(registry)
                .record(Duration.ofNanos(Math.max(0, nanos)));
    }

    private void gets(String domain, String result) {
        Counter.builder("cache.gets")
                .tag("domain", domain)
                .tag("result", result)
                .register(registry)
                .increment();
    }
}
