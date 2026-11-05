package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.agent.TaskCancelledException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LlmErrorClassifierTest {

    @Test
    void classifiesRateLimitErrors() {
        assertThat(classifyMessage("429 Too Many Requests")).isEqualTo(LlmErrorKind.RATE_LIMIT);
        assertThat(classifyMessage("1305 当前模型并发比较高，请稍后重试")).isEqualTo(LlmErrorKind.RATE_LIMIT);
        assertThat(classifyMessage("rate limit exceeded, retry later")).isEqualTo(LlmErrorKind.RATE_LIMIT);
        assertThat(classifyMessage("Retry-After: 60")).isEqualTo(LlmErrorKind.RATE_LIMIT);
        assertThat(classifyMessage("TPM quota exhausted")).isEqualTo(LlmErrorKind.RATE_LIMIT);
    }

    @Test
    void classifiesTransientServerErrors() {
        assertThat(classifyMessage("500 Internal Server Error")).isEqualTo(LlmErrorKind.TRANSIENT);
        assertThat(classifyMessage("502 Bad Gateway")).isEqualTo(LlmErrorKind.TRANSIENT);
        assertThat(classifyMessage("503 Service Unavailable")).isEqualTo(LlmErrorKind.TRANSIENT);
        assertThat(classifyMessage("HTTP 504")).isEqualTo(LlmErrorKind.TRANSIENT);
        assertThat(classifyMessage("server error")).isEqualTo(LlmErrorKind.TRANSIENT);
    }

    @Test
    void classifiesTimeouts() {
        assertThat(classifyMessage("read timeout")).isEqualTo(LlmErrorKind.TIMEOUT);
        assertThat(classifyMessage("socket timeout")).isEqualTo(LlmErrorKind.TIMEOUT);
        assertThat(classifyMessage("request timed out")).isEqualTo(LlmErrorKind.TIMEOUT);
        assertThat(classifyMessage("504 Gateway Timeout")).isEqualTo(LlmErrorKind.TIMEOUT);
    }

    @Test
    void classifiesAuthErrors() {
        assertThat(classifyMessage("401 Unauthorized")).isEqualTo(LlmErrorKind.AUTH);
        assertThat(classifyMessage("403 Forbidden")).isEqualTo(LlmErrorKind.AUTH);
        assertThat(classifyMessage("invalid api key")).isEqualTo(LlmErrorKind.AUTH);
    }

    @Test
    void classifiesBadRequests() {
        assertThat(classifyMessage("400 Bad Request: invalid model")).isEqualTo(LlmErrorKind.BAD_REQUEST);
        assertThat(classifyMessage("422 Unprocessable Entity")).isEqualTo(LlmErrorKind.BAD_REQUEST);
        assertThat(classifyMessage("missing parameter: messages")).isEqualTo(LlmErrorKind.BAD_REQUEST);
    }

    @Test
    void classifiesCancellation() {
        assertThat(LlmErrorClassifier.classify(new TaskCancelledException())).isEqualTo(LlmErrorKind.CANCELLED);
        assertThat(LlmErrorClassifier.classify(new InterruptedException())).isEqualTo(LlmErrorKind.CANCELLED);
        assertThat(LlmErrorClassifier.classify(new RuntimeException("wrapped", new TaskCancelledException())))
                .isEqualTo(LlmErrorKind.CANCELLED);
        assertThat(LlmErrorClassifier.classify(new IllegalStateException("等待许可被中断", new InterruptedException())))
                .isEqualTo(LlmErrorKind.CANCELLED);
    }

    @Test
    void classifiesUnknown() {
        assertThat(LlmErrorClassifier.classify((Throwable) null)).isEqualTo(LlmErrorKind.UNKNOWN);
        assertThat(LlmErrorClassifier.classify(new RuntimeException())).isEqualTo(LlmErrorKind.UNKNOWN);
        assertThat(LlmErrorClassifier.classify(new RuntimeException("connection reset by peer"))).isEqualTo(LlmErrorKind.UNKNOWN);
    }

    @Test
    void cancellationWinsOverMessageMarkers() {
        assertThat(LlmErrorClassifier.classify(new TaskCancelledException("429 Too Many Requests")))
                .isEqualTo(LlmErrorKind.CANCELLED);
    }

    @Test
    void timeoutWinsOverTransientMarkers() {
        // "gateway timeout" 同时命中 5xx 与超时特征，按优先级归为超时
        assertThat(classifyMessage("gateway timeout")).isEqualTo(LlmErrorKind.TIMEOUT);
    }

    @Test
    void gatewayExceptionKindWinsOverMessageMarkers() {
        assertThat(LlmErrorClassifier.classify(
                new LlmGatewayException(LlmErrorKind.BUSY, "429 fake"))).isEqualTo(LlmErrorKind.BUSY);
        assertThat(LlmErrorClassifier.classify(
                new RuntimeException("wrapped", new LlmGatewayException(LlmErrorKind.AUTH, "x"))))
                .isEqualTo(LlmErrorKind.AUTH);
    }

    @Test
    void retryableKindsMatchPolicy() {
        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.RATE_LIMIT)).isTrue();
        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.TRANSIENT)).isTrue();
        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.TIMEOUT)).isTrue();
        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.UNKNOWN)).isTrue();

        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.CANCELLED)).isFalse();
        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.AUTH)).isFalse();
        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.BAD_REQUEST)).isFalse();
        assertThat(LlmErrorClassifier.retryable(LlmErrorKind.BUSY)).isFalse();
    }

    @Test
    void breakerFailureKindsMatchPolicy() {
        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.RATE_LIMIT)).isTrue();
        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.TRANSIENT)).isTrue();
        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.TIMEOUT)).isTrue();
        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.AUTH)).isTrue();
        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.UNKNOWN)).isTrue();

        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.CANCELLED)).isFalse();
        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.BAD_REQUEST)).isFalse();
        assertThat(LlmErrorClassifier.countsAsBreakerFailure(LlmErrorKind.BUSY)).isFalse();
    }

    private static LlmErrorKind classifyMessage(String message) {
        return LlmErrorClassifier.classify(new RuntimeException(message));
    }
}
