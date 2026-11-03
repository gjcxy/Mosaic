package com.xtfcg.orchestraresearch.memory.api;

/** 工作记忆分区启动请求：batchId/taskText 可选。 */
public record PartitionStartRequest(String groupId, String batchId, int ordinal, int round,
                                    String writer, String taskText) {
}
