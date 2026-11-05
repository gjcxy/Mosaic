package com.xtfcg.orchestraresearch.llm.gateway;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** 可推进的测试时钟，避免真实 sleep */
final class MutableClock extends Clock {

    private Instant instant = Instant.parse("2026-01-01T00:00:00Z");

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Instant instant() {
        return instant;
    }

    void advance(Duration duration) {
        instant = instant.plus(duration);
    }
}
