package com.xtfcg.orchestraresearch.rag.embedding;
import com.xtfcg.orchestraresearch.rag.ingest.ImportException;

/**
 * 嵌入服务异常（API 不可达、响应维度不符、重试耗尽等）
 */
public class EmbeddingException extends ImportException {

    public EmbeddingException(String message) {
        super(message);
    }

    public EmbeddingException(String message, Throwable cause) {
        super(message, cause);
    }
}
