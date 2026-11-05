package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

/**
 * 默认网关实现：按角色候选链逐级降级，每个候选内先过熔断与并发闸门，
 * 失败按错误类别重试，候选耗尽进入下一候选，全部失败由终结降级收尾。
 */
@Slf4j
public class DefaultLlmGateway implements LlmGateway {

    private final Map<LlmRole, LlmRoute> routes;
    private final LlmCallCounter callCounter;
    private final LlmCallLogger callLogger;
    private final LlmRetryPolicy retryPolicy;
    private final LlmBulkhead bulkhead;
    private final LlmCircuitBreakerRegistry circuitBreakers;

    public DefaultLlmGateway(Map<LlmRole, LlmRoute> routes,
                             LlmCallCounter callCounter,
                             LlmCallLogger callLogger,
                             LlmRetryPolicy retryPolicy,
                             LlmBulkhead bulkhead,
                             LlmCircuitBreakerRegistry circuitBreakers) {
        this.routes = routes;
        this.callCounter = callCounter;
        this.callLogger = callLogger;
        this.retryPolicy = retryPolicy;
        this.bulkhead = bulkhead;
        this.circuitBreakers = circuitBreakers;
    }

    @Override
    public ChatResponse call(LlmRole role, Prompt prompt) {
        var route = route(role);
        var callId = UUID.randomUUID().toString();
        var failures = new ArrayList<LlmAttemptFailure>();

        for (var candidate : route.candidates()) {
            var breaker = circuitBreakers.get(role, candidate.id());
            if (!breaker.allowRequest()) {
                log.warn("llm.gateway 候选熔断打开，跳过 role={} candidate={}", role.configKey(), candidate.id());
                failures.add(new LlmAttemptFailure(candidate.id(), LlmErrorKind.UNKNOWN, 0,
                        new LlmGatewayException(LlmErrorKind.UNKNOWN,
                                "候选熔断打开: " + breaker.lastFailure())));
                continue;
            }
            try {
                return callCandidate(role, candidate, prompt, callId, breaker);
            } catch (CandidateCallFailure failure) {
                failures.add(new LlmAttemptFailure(candidate.id(), failure.kind(),
                        failure.attempts(), failure.getCause()));
            }
        }
        return route.terminalDegradation().degrade(role, prompt, failures);
    }

    @Override
    public Flux<ChatResponse> stream(LlmRole role, Prompt prompt) {
        var candidate = route(role).candidates().get(0);
        return Flux.defer(() -> {
            bulkhead.acquire();
            var callId = UUID.randomUUID().toString();
            var startedAt = System.nanoTime();
            callCounter.increment();
            Flux<ChatResponse> stream;
            try {
                stream = candidate.model().stream(prompt);
            } catch (RuntimeException e) {
                callLogger.logCall(new LlmCallLog(
                        callId, role, candidate.id(), 1, true, elapsedMs(startedAt), "error"));
                bulkhead.release();
                return Flux.error(e);
            }
            return stream.doFinally(signal -> {
                callLogger.logCall(new LlmCallLog(
                        callId, role, candidate.id(), 1, true, elapsedMs(startedAt), outcome(signal)));
                bulkhead.release();
            });
        });
    }

    private ChatResponse callCandidate(LlmRole role, LlmCandidate candidate, Prompt prompt,
                                       String callId, LlmCircuitBreaker breaker) {
        for (int attempt = 1; ; attempt++) {
            var startedAt = System.nanoTime();
            bulkhead.acquire();
            try {
                callCounter.increment();
                var response = candidate.model().call(prompt);
                breaker.onSuccess();
                callLogger.logCall(new LlmCallLog(
                        callId, role, candidate.id(), attempt, false, elapsedMs(startedAt), "success"));
                return response;
            } catch (RuntimeException e) {
                var kind = LlmErrorClassifier.classify(e);
                callLogger.logCall(new LlmCallLog(
                        callId, role, candidate.id(), attempt, false, elapsedMs(startedAt), "error"));
                if (kind == LlmErrorKind.CANCELLED) {
                    breaker.onIgnored();
                    throw e;
                }
                if (LlmErrorClassifier.countsAsBreakerFailure(kind)) {
                    breaker.onFailure();
                } else {
                    breaker.onIgnored();
                }
                var maxAttempts = retryPolicy.maxAttempts(kind);
                if (!LlmErrorClassifier.retryable(kind)
                        || attempt >= maxAttempts
                        || !retryPolicy.tryConsumeBudget(role, candidate.id())) {
                    throw new CandidateCallFailure(kind, attempt, e);
                }
                var backoffMs = retryPolicy.backoffMs(attempt, kind, e);
                log.warn("llm.gateway 重试 callId={} role={} candidate={} attempt={}/{} kind={} backoffMs={}",
                        callId, role.configKey(), candidate.id(), attempt, maxAttempts, kind, backoffMs);
                retryPolicy.sleep(backoffMs);
            } finally {
                bulkhead.release();
            }
        }
    }

    private LlmRoute route(LlmRole role) {
        var route = routes.get(role);
        if (route == null) {
            throw new IllegalArgumentException("未配置 LLM 路由: " + role);
        }
        return route;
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

    /** 单个候选重试耗尽后的内部信号，携带类别与尝试次数供降级记录 */
    private static final class CandidateCallFailure extends RuntimeException {

        private final LlmErrorKind kind;
        private final int attempts;

        CandidateCallFailure(LlmErrorKind kind, int attempts, Throwable cause) {
            super(cause);
            this.kind = kind;
            this.attempts = attempts;
        }

        LlmErrorKind kind() {
            return kind;
        }

        int attempts() {
            return attempts;
        }
    }
}
