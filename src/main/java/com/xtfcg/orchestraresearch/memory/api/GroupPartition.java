package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupPartition {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private Identity identity;
    private String batchId;
    private int ordinal;
    private String writer;
    private int round;
    private long seq;
    private PartitionStatus status;
    private PartialTaskState state;
    private long updatedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Identity {
        private String conversationId;
        private String taskId;
        private String groupId;
    }
}
