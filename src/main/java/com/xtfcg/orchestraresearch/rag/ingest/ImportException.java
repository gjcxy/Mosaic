package com.xtfcg.orchestraresearch.rag.ingest;

/**
 * 知识导入流程异常（文档解析为空、分块超限、入库失败等）
 */
public class ImportException extends RuntimeException {

    public ImportException(String message) {
        super(message);
    }

    public ImportException(String message, Throwable cause) {
        super(message, cause);
    }
}
