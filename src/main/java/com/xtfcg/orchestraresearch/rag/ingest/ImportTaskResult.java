package com.xtfcg.orchestraresearch.rag.ingest;
import com.xtfcg.orchestraresearch.rag.SourceType;

/**
 * 导入任务结果快照（REST 响应载体）
 *
 * @param taskId         任务 ID（文件指纹命中已导入时为空）
 * @param fileName       文件名
 * @param fileHash       SHA-256 文件指纹
 * @param sourceType     来源类型
 * @param status         任务状态
 * @param totalChunks    分块总数
 * @param importedChunks 实际入库块数
 * @param dedupedChunks  语义去重跳过的块数
 * @param errorMsg       失败原因
 * @param elapsedMs      耗时（毫秒）
 * @param duplicate      文件指纹去重命中（该文件此前已成功导入，本次跳过）
 */
public record ImportTaskResult(
        String taskId,
        String fileName,
        String fileHash,
        SourceType sourceType,
        ImportTaskStatus status,
        int totalChunks,
        int importedChunks,
        int dedupedChunks,
        String errorMsg,
        long elapsedMs,
        boolean duplicate) {
}
