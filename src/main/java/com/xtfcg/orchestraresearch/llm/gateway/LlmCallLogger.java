package com.xtfcg.orchestraresearch.llm.gateway;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 结构化调用日志：每次候选调用一行，不记录 prompt/response 正文。
 */
@Slf4j
@Component
public class LlmCallLogger {

    public void logCall(LlmCallLog entry) {
        log.info("llm.gateway callId={} role={} candidate={} attempt={} stream={} latencyMs={} outcome={}",
                entry.callId(),
                entry.role().configKey(),
                entry.candidate(),
                entry.attempt(),
                entry.stream(),
                entry.latencyMs(),
                entry.outcome());
    }
}
