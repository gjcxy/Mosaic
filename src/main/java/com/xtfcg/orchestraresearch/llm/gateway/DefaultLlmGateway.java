package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.util.Map;
import java.util.UUID;

/**
 * 默认网关实现：主候选直通 + 并发闸门 + 按错误类别重试；
 * 熔断与备用候选降级在后续阶段接入。
 */
@Slf4j
public class DefaultLlmGateway implements LlmGateway {

    static final String PRIMARY_CANDIDATE = "primary";

    private final Map<LlmRole, ChatModel> models;
    private final LlmCallCounter callCounter;
    private final LlmCallLogger callLogger;
    private final LlmRetryPolicy retryPolicy;
    private final LlmBulkhead bulkhead;

    public DefaultLlmGateway(Map<LlmRole, ChatModel> models,
                             LlmCallCounter callCounter,
                             LlmCallLogger callLogger,
                             LlmRetryPolicy retryPolicy,
                             LlmBulkhead bulkhead) {
        this.models = models;
        this.callCounter = callCounter;
        this.callLogger = callLogger;
        this.retryPolicy = retryPolicy;
        this.bulkhead = bulkhead;
    }

    @Override
    public ChatResponse call(LlmRole role, Prompt prompt) {
        var model = model(role);
        var callId = UUID.randomUUID().toString();
        for (int attempt = 1; ; attempt++) {
            var startedAt = System.nanoTime();
            bulkhead.acquire();
            try {
                callCounter.increment();
                var response = model.call(prompt);
                callLogger.logCall(new LlmCallLog(
                        callId, role, PRIMARY_CANDIDATE, attempt, false, elapsedMs(startedAt), "success"));
                return response;
            } catch (RuntimeException e) {
                var kind = LlmErrorClassifier.classify(e);
                callLogger.logCall(new LlmCallLog(
                        callId, role, PRIMARY_CANDIDATE, attempt, false, elapsedMs(startedAt), "error"));
                var maxAttempts = retryPolicy.maxAttempts(kind);
                if (kind == LlmErrorKind.CANCELLED
                        || !LlmErrorClassifier.retryable(kind)
                        || attempt >= maxAttempts
                        || !retryPolicy.tryConsumeBudget(role, PRIMARY_CANDIDATE)) {
                    throw e;
                }
                var backoffMs = retryPolicy.backoffMs(attempt, kind, e);
                log.warn("llm.gateway 重试 callId={} role={} candidate={} attempt={}/{} kind={} backoffMs={}",
                        callId, role.configKey(), PRIMARY_CANDIDATE, attempt, maxAttempts, kind, backoffMs);
                retryPolicy.sleep(backoffMs);
            } finally {
                bulkhead.release();
            }
        }
    }

    @Override
    public Flux<ChatResponse> stream(LlmRole role, Prompt prompt) {
        var model = model(role);
        return Flux.defer(() -> {
            bulkhead.acquire();
            var callId = UUID.randomUUID().toString();
            var startedAt = System.nanoTime();
            callCounter.increment();
            Flux<ChatResponse> stream;
            try {
                stream = model.stream(prompt);
            } catch (RuntimeException e) {
                callLogger.logCall(new LlmCallLog(
                        callId, role, PRIMARY_CANDIDATE, 1, true, elapsedMs(startedAt), "error"));
                bulkhead.release();
                return Flux.error(e);
            }
            return stream.doFinally(signal -> {
                callLogger.logCall(new LlmCallLog(
                        callId, role, PRIMARY_CANDIDATE, 1, true, elapsedMs(startedAt), outcome(signal)));
                bulkhead.release();
            });
        });
    }

    private ChatModel model(LlmRole role) {
        var model = models.get(role);
        if (model == null) {
            throw new IllegalArgumentException("未配置 LLM 角色: " + role);
        }
        return model;
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private static String outcome(SignalType signal) {
        return switch (signal) {
            case ON_COMPLETE -> "success";
            case ON_ERROR -> "error";
            case CANCEL -> "cancelled";
            default -> "unknown";
        };
    }
}
