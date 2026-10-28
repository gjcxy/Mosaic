package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;
import java.util.Optional;

public interface WorkingMemoryService {

    GroupPartition start(TaskIdentity identity, String groupId, String batchId,
                         int ordinal, int round, String writer, String taskText);

    void append(PartitionWrite write);

    Optional<GroupPartition> load(String taskId, String groupId);

    List<GroupPartition> loadAll(String taskId);

    TaskState merge(String taskId);

    TaskState finish(TaskIdentity identity, TaskStatus status, TaskOutcome outcome);

    Optional<ResumeView> restore(String taskId);
}
