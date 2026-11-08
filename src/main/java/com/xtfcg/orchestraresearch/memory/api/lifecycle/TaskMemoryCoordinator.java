package com.xtfcg.orchestraresearch.memory.api.lifecycle;

import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
/**
 * Agent 唯一记忆入口：生命周期、分区写入、合并与晋升统一从这里走。
 */
public interface TaskMemoryCoordinator {

    MemorySession begin(SessionStartRequest request);

    ContextBundle assemble(MemorySession session, int tokenBudget);

    GroupPartition onStepStarted(MemorySession session, PartitionStartRequest request);

    void onStepCompleted(MemorySession session, PartitionWrite write);

    TaskState merge(MemorySession session);

    void onTaskFinished(MemorySession session, TaskOutcome outcome);

    void onTaskCancelled(MemorySession session, String reason);
}
