package com.xtfcg.orchestraresearch.memory.api;

/** 工作记忆分区键：taskId + groupId。 */
public record PartitionKey(String taskId, String groupId) {

    public boolean isValid() {
        return taskId != null && !taskId.isBlank()
                && groupId != null && !groupId.isBlank();
    }
}
