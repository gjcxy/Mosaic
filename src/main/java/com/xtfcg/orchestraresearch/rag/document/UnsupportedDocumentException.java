package com.xtfcg.orchestraresearch.rag.document;
import com.xtfcg.orchestraresearch.rag.ingest.ImportException;

/**
 * 不支持的文档格式异常（当前仅支持 docx/txt/md）
 */
public class UnsupportedDocumentException extends ImportException {

    public UnsupportedDocumentException(String message) {
        super(message);
    }
}
