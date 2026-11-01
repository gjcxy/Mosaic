package com.xtfcg.orchestraresearch.memory.api;

/**
 * Agent 唯一记忆入口：生命周期、分区写入、合并与晋升统一从这里走。
 */
public interface TaskMemoryCoordinator {

    MemorySession begin(String conversationId, String userId, String userText);

    ContextBundle assemble(MemorySession session, int tokenBudget);

    GroupPartition onStepStarted(MemorySession session, String groupId, String batchId,
                                 int ordinal, int round, String writer, String taskText);

    void onStepCompleted(MemorySession session, PartitionWrite write);

    TaskState merge(MemorySession session);

    void onTaskFinished(MemorySession session, TaskOutcome outcome);

    void onTaskCancelled(MemorySession session, String reason);
}
