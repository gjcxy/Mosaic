package com.xtfcg.orchestraresearch.memory.working;


import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionKey;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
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
