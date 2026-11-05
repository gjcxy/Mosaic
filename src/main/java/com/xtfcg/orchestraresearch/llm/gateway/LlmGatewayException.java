package com.xtfcg.orchestraresearch.llm.gateway;

/**
 * 网关统一异常：携带错误类别，供分类器直接读取而不再依赖消息特征串。
 */
public class LlmGatewayException extends RuntimeException {

    private final LlmErrorKind kind;

    public LlmGatewayException(LlmErrorKind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public LlmGatewayException(LlmErrorKind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public LlmErrorKind kind() {
        return kind;
    }
}
