package com.xtfcg.orchestraresearch.rag.ingest;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;

import cn.hutool.core.util.IdUtil;
import lombok.Data;
import lombok.Getter;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 知识导入任务状态载体
 * <p>
 * 状态机：PENDING → RUNNING → SUCCESS/FAILED；
 * 统计计数用 AtomicInteger（池内线程写、HTTP 轮询读），状态用 volatile 保证可见性。
 */
@Getter
public class ImportTask {

    private final String taskId = IdUtil.fastSimpleUUID();
    private final String fileName;
    private final String fileHash;
    private final SourceType sourceType;
    private final DocMetadata metadata;
    private final long createdAt = System.currentTimeMillis();

    /** 上传文档落盘路径（UPLOAD 来源才有值；重启后重导的数据源，见 PendingImportRecoverer） */
    private String filePath;

    private volatile ImportTaskStatus status = ImportTaskStatus.PENDING;
    private volatile String errorMsg;
    private volatile long finishedAt;

    private final AtomicInteger totalChunks = new AtomicInteger();
    private final AtomicInteger importedChunks = new AtomicInteger();
    private final AtomicInteger dedupedChunks = new AtomicInteger();

    public ImportTask(String fileName, String fileHash, SourceType sourceType) {
        this(fileName, fileHash, sourceType, DocMetadata.BUILTIN_FALLBACK);
    }

    public ImportTask(String fileName, String fileHash, SourceType sourceType, DocMetadata metadata) {
        this.fileName = fileName;
        this.fileHash = fileHash;
        this.sourceType = sourceType;
        this.metadata = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
    }

    void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    void setStatus(ImportTaskStatus status) {
        this.status = status;
    }

    void setErrorMsg(String errorMsg) {
        this.errorMsg = errorMsg;
    }

    void setFinishedAt(long finishedAt) {
        this.finishedAt = finishedAt;
    }

    /**
     * 返回只读快照（供 REST 轮询），耗时按未完成时实时计算。
     */
    public ImportTaskResult snapshot() {
        var finished = this.finishedAt > 0 ? this.finishedAt : System.currentTimeMillis();
        return new ImportTaskResult(
                taskId, fileName, fileHash, sourceType, status,
                totalChunks.get(), importedChunks.get(), dedupedChunks.get(),
                errorMsg, finished - createdAt, false);
    }
}
