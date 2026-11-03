package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;
import java.util.Optional;

public interface WorkingMemoryService {

    GroupPartition start(TaskIdentity identity, PartitionStartRequest request);

    void append(PartitionWrite write);

    Optional<GroupPartition> load(PartitionKey key);

    List<GroupPartition> loadAll(String taskId);

    TaskState merge(String taskId);

    TaskState finish(TaskIdentity identity, TaskStatus status, TaskOutcome outcome);

    Optional<ResumeView> restore(String taskId);
}
