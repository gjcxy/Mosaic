package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.agent.TaskCancelledException;

import java.util.Locale;
import java.util.concurrent.CancellationException;

/**
 * LLM 调用错误分类：从 {@link com.xtfcg.orchestraresearch.agent.LLMCallRetry} 提取，
 * 供调用点重试与网关重试/熔断/降级共用。
 * <p>
 * 优先级 CANCELLED → TIMEOUT → RATE_LIMIT → TRANSIENT → AUTH → BAD_REQUEST → UNKNOWN：
 * "gateway timeout" 同时含 5xx 与超时特征，必须归为超时而不是瞬时错误。
 */
public final class LlmErrorClassifier {

    /** 限流特征串：中英文网关通用，小写匹配 */
    private static final String[] RATE_LIMIT_MARKERS = {
            "429", "1305", "并发", "rate limit", "rate-limit", "too many requests",
            "retry-after", "rpm", "tpm", "qps"
    };

    /** 瞬时服务端错误特征串 */
    private static final String[] TRANSIENT_MARKERS = {
            "500", "502", "503", "504", "internal server error", "bad gateway",
            "service unavailable", "gateway timeout", "server error"
    };

    private static final String[] TIMEOUT_MARKERS = {
            "socket timeout", "read timeout", "timed out", "timeout", "gateway timeout"
    };

    private static final String[] AUTH_MARKERS = {
            "401", "403", "invalid api key", "unauthorized"
    };

    private static final String[] BAD_REQUEST_MARKERS = {
            "400", "422", "invalid model", "missing parameter"
    };

    /**
     * 对异常链分类：任一节点命中即按该类别返回。
     */
    public static LlmErrorKind classify(Throwable throwable) {
        if (throwable == null) {
            return LlmErrorKind.UNKNOWN;
        }
        if (matchesCause(throwable, LlmErrorClassifier::isCancellation)) {
            return LlmErrorKind.CANCELLED;
        }
        var gatewayKind = findGatewayKind(throwable);
        if (gatewayKind != null) {
            return gatewayKind;
        }
        if (matchesMarker(throwable, TIMEOUT_MARKERS)) {
            return LlmErrorKind.TIMEOUT;
        }
        if (matchesMarker(throwable, RATE_LIMIT_MARKERS)) {
            return LlmErrorKind.RATE_LIMIT;
        }
        if (matchesMarker(throwable, TRANSIENT_MARKERS)) {
            return LlmErrorKind.TRANSIENT;
        }
        if (matchesMarker(throwable, AUTH_MARKERS)) {
            return LlmErrorKind.AUTH;
        }
        if (matchesMarker(throwable, BAD_REQUEST_MARKERS)) {
            return LlmErrorKind.BAD_REQUEST;
        }
        return LlmErrorKind.UNKNOWN;
    }

    /** 是否值得原地重试 */
    public static boolean retryable(LlmErrorKind kind) {
        return switch (kind) {
            case RATE_LIMIT, TRANSIENT, TIMEOUT, UNKNOWN -> true;
            case CANCELLED, AUTH, BAD_REQUEST, BUSY -> false;
        };
    }

    /** 是否允许降级到下一候选（取消、参数错误、闸门超时不降级） */
    public static boolean degradable(LlmErrorKind kind) {
        return switch (kind) {
            case RATE_LIMIT, TRANSIENT, TIMEOUT, AUTH, UNKNOWN -> true;
            case CANCELLED, BAD_REQUEST, BUSY -> false;
        };
    }

    /** 是否计入熔断失败率（取消、参数错误、闸门超时不算候选模型故障） */
    public static boolean countsAsBreakerFailure(LlmErrorKind kind) {
        return switch (kind) {
            case RATE_LIMIT, TRANSIENT, TIMEOUT, AUTH, UNKNOWN -> true;
            case CANCELLED, BAD_REQUEST, BUSY -> false;
        };
    }

    private static boolean isCancellation(Throwable t) {
        return t instanceof TaskCancelledException
                || t instanceof InterruptedException
                || t instanceof CancellationException;
    }

    /** 网关异常自带类别，优先于消息特征串；遍历异常链以识别被包装的网关异常 */
    private static LlmErrorKind findGatewayKind(Throwable t) {
        for (var cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof LlmGatewayException gatewayException) {
                return gatewayException.kind();
            }
        }
        return null;
    }

    private static boolean matchesCause(Throwable t, java.util.function.Predicate<Throwable> predicate) {
        for (var cur = t; cur != null; cur = cur.getCause()) {
            if (predicate.test(cur)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesMarker(Throwable t, String[] markers) {
        return matchesCause(t, cur -> {
            var msg = cur.getMessage();
            if (msg == null) {
                return false;
            }
            var lower = msg.toLowerCase(Locale.ROOT);
            for (var marker : markers) {
                if (lower.contains(marker)) {
                    return true;
                }
            }
            return false;
        });
    }

    private LlmErrorClassifier() {
    }
}
