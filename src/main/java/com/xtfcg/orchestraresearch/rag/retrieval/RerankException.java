package com.xtfcg.orchestraresearch.rag.retrieval;

/**
 * 精排请求或响应异常；调用方捕获后回退 RRF 顺序。
 */
public class RerankException extends RuntimeException {

    public RerankException(String message) {
        super(message);
    }

    public RerankException(String message, Throwable cause) {
        super(message, cause);
    }
}
