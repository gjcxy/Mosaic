package com.xtfcg.orchestraresearch.memory.api.working;

import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 工作记忆的单写者分区写入载体。 */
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

    /** 分区身份：会话、任务与分区 ID。 */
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
