package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
    private final LlmMetrics metrics;
    private final LlmTokenCounter tokenCounter;

    public DefaultLlmGateway(Map<LlmRole, LlmRoute> routes,
                             LlmCallCounter callCounter,
                             LlmCallLogger callLogger,
                             LlmRetryPolicy retryPolicy,
                             LlmBulkhead bulkhead,
                             LlmCircuitBreakerRegistry circuitBreakers,
                             LlmMetrics metrics) {
        this(routes, callCounter, callLogger, retryPolicy, bulkhead, circuitBreakers,
                metrics, new LlmTokenCounter());
    }

    public DefaultLlmGateway(Map<LlmRole, LlmRoute> routes,
                             LlmCallCounter callCounter,
                             LlmCallLogger callLogger,
                             LlmRetryPolicy retryPolicy,
                             LlmBulkhead bulkhead,
                             LlmCircuitBreakerRegistry circuitBreakers,
                             LlmMetrics metrics,
                             LlmTokenCounter tokenCounter) {
        this.routes = routes;
        this.callCounter = callCounter;
        this.callLogger = callLogger;
        this.retryPolicy = retryPolicy;
        this.bulkhead = bulkhead;
        this.circuitBreakers = circuitBreakers;
        this.metrics = metrics;
        this.tokenCounter = tokenCounter;
    }

    @Override
    public ChatResponse call(LlmRole role, Prompt prompt) {
        var route = route(role);
        var callId = UUID.randomUUID().toString();
        var failures = new ArrayList<LlmAttemptFailure>();

        for (int index = 0; index < route.candidates().size(); index++) {
            var candidate = route.candidates().get(index);
            var breaker = circuitBreakers.get(role, candidate.id());
            metrics.bindCircuitState(role, candidate.id(), breaker);
            if (!breaker.allowRequest()) {
                log.warn("llm.gateway 候选熔断打开，跳过 role={} candidate={}", role.configKey(), candidate.id());
                failures.add(new LlmAttemptFailure(candidate.id(), LlmErrorKind.UNKNOWN, 0,
                        new LlmGatewayException(LlmErrorKind.UNKNOWN,
                                "候选熔断打开: " + breaker.lastFailure())));
                continue;
            }
            try {
                return callCandidate(role, candidate, prompt, callId, breaker, "blocking");
            } catch (CandidateCallFailure failure) {
                failures.add(new LlmAttemptFailure(candidate.id(), failure.kind(),
                        failure.attempts(), failure.getCause()));
                if (!LlmErrorClassifier.degradable(failure.kind())) {
                    // 参数错误等不带到备用模型，直接走终结降级
                    break;
                }
                var next = index + 1 < route.candidates().size()
                        ? route.candidates().get(index + 1).id() : null;
                if (next != null) {
                    metrics.fallback(role, candidate.id(), next);
                    LlmCallContextHolder.update(ctx ->
                            ctx.withFallback(candidate.id(), next, failure.kind().name()));
                }
            }
        }
        return route.terminalDegradation().degrade(role, prompt, failures);
    }

    @Override
    public Flux<ChatResponse> stream(LlmRole role, Prompt prompt) {
        var route = route(role);
        var callId = UUID.randomUUID().toString();
        return Flux.deferContextual(context -> {
            LlmStreamRetryListener listener = context.getOrDefault(LlmGateway.RETRY_LISTENER_KEY, null);
            return streamCandidates(route, 0, prompt, callId, listener, new ArrayList<>());
        });
    }

    /**
     * 流式候选链：首块前可重试、可降级；首块后错误原样传播（避免重放导致重复文本）。
     * 取消不做重试/降级，由 Reactor 取消信号直接结束订阅。
     */
    private Flux<ChatResponse> streamCandidates(LlmRoute route, int index, Prompt prompt, String callId,
                                                LlmStreamRetryListener listener,
                                                List<LlmAttemptFailure> failures) {
        if (index >= route.candidates().size()) {
            return Flux.defer(() -> {
                try {
                    return Flux.just(route.terminalDegradation()
                            .degrade(route.role(), prompt, failures));
                } catch (RuntimeException e) {
                    return Flux.error(e);
                }
            });
        }
        var candidate = route.candidates().get(index);
        return Flux.defer(() -> {
            var breaker = circuitBreakers.get(route.role(), candidate.id());
            metrics.bindCircuitState(route.role(), candidate.id(), breaker);
            if (!breaker.allowRequest()) {
                log.warn("llm.gateway 候选熔断打开，跳过 role={} candidate={}",
                        route.role().configKey(), candidate.id());
                failures.add(new LlmAttemptFailure(candidate.id(), LlmErrorKind.UNKNOWN, 0,
                        new LlmGatewayException(LlmErrorKind.UNKNOWN,
                                "候选熔断打开: " + breaker.lastFailure())));
                return streamCandidates(route, index + 1, prompt, callId, listener, failures);
            }
            var firstChunk = new AtomicBoolean(false);
            var attempts = new AtomicInteger();
            return streamCandidate(route.role(), candidate, prompt, callId, breaker, listener, attempts, firstChunk)
                    .doOnNext(ignored -> firstChunk.set(true))
                    .onErrorResume(error -> {
                        var kind = LlmErrorClassifier.classify(error);
                        failures.add(new LlmAttemptFailure(candidate.id(), kind,
                                attempts.get(), error));
                        if (firstChunk.get() || !LlmErrorClassifier.degradable(kind)) {
                            return Flux.error(error);
                        }
                        var next = index + 1 < route.candidates().size()
                                ? route.candidates().get(index + 1).id() : null;
                        if (next != null) {
                            metrics.fallback(route.role(), candidate.id(), next);
                            LlmCallContextHolder.update(ctx ->
                                    ctx.withFallback(candidate.id(), next, kind.name()));
                        }
                        return streamCandidates(route, index + 1, prompt, callId, listener, failures);
                    });
        });
    }

    private Flux<ChatResponse> streamCandidate(LlmRole role, LlmCandidate candidate, Prompt prompt,
                                               String callId, LlmCircuitBreaker breaker,
                                               LlmStreamRetryListener listener,
                                               AtomicInteger attempts, AtomicBoolean firstChunk) {
        if (!candidate.streamingCapable()) {
            // 备用候选不支持流式：用阻塞调用包成单块（stream_mode=degraded）
            return Flux.defer(() -> {
                try {
                    return Flux.just(callCandidate(role, candidate, prompt, callId, breaker, "degraded"));
                } catch (CandidateCallFailure failure) {
                    return Flux.error(failure.getCause() == null ? failure : failure.getCause());
                }
            });
        }
        return Flux.defer(() -> {
            bulkhead.acquire();
            var attempt = attempts.incrementAndGet();
            var startedAt = System.nanoTime();
            callCounter.increment();
            LlmCallContextHolder.update(ctx -> ctx.withAttempt(role.configKey(), candidate.id(),
                    attempt, 0, attempt - 1, breaker.state().name(), "streaming"));
            Flux<ChatResponse> inner;
            try {
                inner = candidate.model().stream(prompt);
            } catch (RuntimeException e) {
                callLogger.logCall(new LlmCallLog(
                        callId, role, candidate.id(), attempt, true, elapsedMs(startedAt), "error"));
                bulkhead.release();
                return Flux.error(e);
            }
            var usage = new AtomicReference<Usage>();
            // 流不发射、不完成、不报错时会永久阻塞订阅线程：按块间空闲计时超时。
            // 必须显式发 LlmGatewayException(TIMEOUT)：Reactor TimeoutException 的消息
            // 不含 "timeout" 特征串，会被分类成 UNKNOWN，重试/降级策略随之失真。
            var stream = candidate.timeoutMs() > 0
                    ? inner.timeout(Duration.ofMillis(candidate.timeoutMs()),
                            Flux.error(new LlmGatewayException(LlmErrorKind.TIMEOUT,
                                    "LLM 流式响应空闲超时(" + candidate.timeoutMs() + "ms)")))
                    : inner;
            return stream
                    .doOnNext(resp -> {
                        if (resp.getMetadata() != null && resp.getMetadata().getUsage() != null) {
                            usage.set(resp.getMetadata().getUsage());
                        }
                    })
                    .doOnError(error -> {
                        var kind = LlmErrorClassifier.classify(error);
                        recordBreaker(breaker, kind);
                        metrics.call(role, candidate.id(), "error");
                        LlmCallContextHolder.update(ctx -> ctx.withFailure(
                                kind, retryPolicy.maxAttempts(kind)));
                        callLogger.logCall(new LlmCallLog(callId, role, candidate.id(), attempt,
                                true, elapsedMs(startedAt), "error"));
                    })
                    .doOnComplete(() -> {
                        recordUsage(role, candidate, usage.get());
                        breaker.onSuccess();
                        metrics.call(role, candidate.id(), "success");
                        callLogger.logCall(new LlmCallLog(callId, role, candidate.id(), attempt,
                                true, elapsedMs(startedAt), "success"));
                    })
                    .doOnCancel(() -> {
                        breaker.onIgnored();
                        callLogger.logCall(new LlmCallLog(callId, role, candidate.id(), attempt,
                                true, elapsedMs(startedAt), "cancelled"));
                    })
                    .doFinally(signal -> bulkhead.release());
        }).retryWhen(Retry.from(companion -> companion.concatMap(signal ->
                streamRetryDecision(role, candidate, breaker, listener, attempts, firstChunk, signal.failure()))));
    }

    private Mono<Long> streamRetryDecision(LlmRole role,
                                           LlmCandidate candidate,
                                           LlmCircuitBreaker breaker,
                                           LlmStreamRetryListener listener,
                                           AtomicInteger attempts,
                                           AtomicBoolean firstChunk,
                                           Throwable failure) {
        var kind = LlmErrorClassifier.classify(failure);
        var attempt = attempts.get();
        var maxAttempts = retryPolicy.maxAttempts(kind);
        if (firstChunk.get()
                || kind == LlmErrorKind.CANCELLED
                || !LlmErrorClassifier.retryable(kind)
                || attempt >= maxAttempts
                || !retryPolicy.tryConsumeBudget(role, candidate.id())) {
            return Mono.error(failure);
        }
        var backoffMs = retryPolicy.backoffMs(attempt, kind, failure);
        metrics.retry(role, candidate.id(), kind);
        log.warn("llm.gateway 流式重试 role={} candidate={} attempt={}/{} kind={} backoffMs={}",
                role.configKey(), candidate.id(), attempt + 1, maxAttempts, kind, backoffMs);
        if (listener != null) {
            listener.onRetry(attempt + 1, maxAttempts, kind, backoffMs);
        }
        return Mono.delay(Duration.ofMillis(backoffMs)).thenReturn(1L);
    }

    private ChatResponse callCandidate(LlmRole role, LlmCandidate candidate, Prompt prompt,
                                       String callId, LlmCircuitBreaker breaker, String streamMode) {
        for (int attempt = 1; ; attempt++) {
            var currentAttempt = attempt;
            var startedAt = System.nanoTime();
            bulkhead.acquire();
            try {
                callCounter.increment();
                LlmCallContextHolder.update(ctx -> ctx.withAttempt(role.configKey(), candidate.id(),
                        currentAttempt, 0, currentAttempt - 1, breaker.state().name(), streamMode));
                var response = candidate.model().call(prompt);
                recordUsage(role, candidate, response);
                breaker.onSuccess();
                metrics.call(role, candidate.id(), "success");
                callLogger.logCall(new LlmCallLog(
                        callId, role, candidate.id(), attempt, false, elapsedMs(startedAt), "success"));
                return response;
            } catch (RuntimeException e) {
                var kind = LlmErrorClassifier.classify(e);
                metrics.call(role, candidate.id(), "error");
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
                LlmCallContextHolder.update(ctx -> ctx.withFailure(kind, maxAttempts));
                if (!LlmErrorClassifier.retryable(kind)
                        || attempt >= maxAttempts
                        || !retryPolicy.tryConsumeBudget(role, candidate.id())) {
                    throw new CandidateCallFailure(kind, attempt, e);
                }
                var backoffMs = retryPolicy.backoffMs(attempt, kind, e);
                metrics.retry(role, candidate.id(), kind);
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

    private void recordUsage(LlmRole role, LlmCandidate candidate, ChatResponse response) {
        var usage = response == null || response.getMetadata() == null
                ? null : response.getMetadata().getUsage();
        recordUsage(role, candidate, usage);
    }

    private void recordUsage(LlmRole role, LlmCandidate candidate, Usage usage) {
        if (usage == null) {
            return;
        }
        tokenCounter.add(role, usage);
        metrics.tokens(role, candidate.id(), usage);
    }

    private static void recordBreaker(LlmCircuitBreaker breaker, LlmErrorKind kind) {
        if (kind == LlmErrorKind.CANCELLED || !LlmErrorClassifier.countsAsBreakerFailure(kind)) {
            breaker.onIgnored();
        } else {
            breaker.onFailure();
        }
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
