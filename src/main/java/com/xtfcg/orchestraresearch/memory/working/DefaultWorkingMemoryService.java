package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionKey;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.AppendResult;
import com.xtfcg.orchestraresearch.memory.storage.WorkingMemoryPartitionStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
public class DefaultWorkingMemoryService implements WorkingMemoryService {

    private final WorkingMemoryPartitionStore store;
    private final WorkingMemoryMerger merger;
    private final WorkingMemorySnapshotCache cache;
    private final WorkingMemoryProperties props;

    public DefaultWorkingMemoryService(WorkingMemoryPartitionStore store,
                                       WorkingMemoryMerger merger,
                                       WorkingMemorySnapshotCache cache,
                                       WorkingMemoryProperties props) {
        this.store = store;
        this.merger = merger;
        this.cache = cache;
        this.props = props;
    }

    @Override
    public GroupPartition start(TaskIdentity identity, PartitionStartRequest request) {
        require(identity != null && StrUtil.isNotBlank(identity.getTaskId()), "taskId is blank");
        require(request != null, "request is required");
        var groupId = request.groupId();
        var writer = request.writer();
        require(StrUtil.isNotBlank(groupId), "groupId is blank");
        require(StrUtil.isNotBlank(writer), "writer is blank");

        var existing = store.find(new PartitionKey(identity.getTaskId(), groupId));
        if (existing.isPresent()) {
            if (!writer.equals(existing.get().getWriter())) {
                throw new IllegalStateException("single-writer violated for groupId " + groupId);
            }
            return existing.get();
        }
        if (store.count(identity.getTaskId()) >= Math.max(1, props.getMaxPartitions())) {
            throw new IllegalStateException("max partitions exceeded for task " + identity.getTaskId());
        }

        var state = PartialTaskState.builder();
        if (GroupIdAllocator.ROOT.equals(groupId)) {
            state.goal(request.taskText());
        }
        var partition = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId(identity.getConversationId())
                        .taskId(identity.getTaskId())
                        .groupId(groupId)
                        .build())
                .batchId(request.batchId())
                .ordinal(request.ordinal())
                .writer(writer)
                .round(request.round())
                .seq(1L)
                .status(PartitionStatus.RUNNING)
                .state(state.build())
                .updatedAt(System.currentTimeMillis())
                .build();
        store.save(partition);
        cache.invalidate(identity.getTaskId());
        return partition;
    }

    @Override
    public void append(PartitionWrite write) {
        if (write == null || StrUtil.isBlank(write.getTaskId()) || StrUtil.isBlank(write.getGroupId())) {
            return;
        }
        var existing = store.find(new PartitionKey(write.getTaskId(), write.getGroupId()));
        if (existing.isEmpty()) {
            log.warn("工作记忆分区不存在，忽略写入（taskId={}, groupId={}）",
                    write.getTaskId(), write.getGroupId());
            return;
        }
        var current = existing.get();
        var accumulated = PartialTaskStateAccumulator.accumulate(
                current.getState(), write.getPartial(), props);
        var updated = GroupPartition.builder()
                .identity(current.getIdentity())
                .batchId(current.getBatchId())
                .ordinal(current.getOrdinal())
                .writer(current.getWriter())
                .round(current.getRound())
                .seq(write.getSeq())
                .status(PartitionStatus.RUNNING)
                .state(accumulated)
                .updatedAt(System.currentTimeMillis())
                .build();
        var result = store.append(write, updated);
        if (result == AppendResult.APPLIED) {
            cache.invalidate(write.getTaskId());
        } else {
            log.warn("工作记忆分区写入未生效: {}（taskId={}, groupId={}, seq={}）",
                    result, write.getTaskId(), write.getGroupId(), write.getSeq());
        }
    }

    @Override
    public Optional<GroupPartition> load(PartitionKey key) {
        return store.find(key);
    }

    @Override
    public List<GroupPartition> loadAll(String taskId) {
        return store.findAll(taskId);
    }

    @Override
    public TaskState merge(String taskId) {
        return snapshot(taskId)
                .map(TaskSnapshot::getMergedState)
                .orElseGet(() -> TaskState.builder().status(TaskStatus.RUNNING).build());
    }

    @Override
    public TaskState finish(TaskIdentity identity, TaskStatus status, TaskOutcome outcome) {
        require(identity != null && StrUtil.isNotBlank(identity.getTaskId()), "taskId is blank");
        if (status != TaskStatus.SUCCEEDED && status != TaskStatus.FAILED && status != TaskStatus.CANCELLED) {
            throw new IllegalArgumentException("finish requires a terminal status");
        }
        var taskId = identity.getTaskId();
        if (store.find(new PartitionKey(taskId, GroupIdAllocator.TERMINAL)).isPresent()) {
            cache.invalidate(taskId);
            return merge(taskId);
        }
        var terminal = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId(identity.getConversationId())
                        .taskId(taskId)
                        .groupId(GroupIdAllocator.TERMINAL)
                        .build())
                .ordinal(Integer.MAX_VALUE)
                .round(Integer.MAX_VALUE)
                .writer("system")
                .seq(1L)
                .status(toPartitionStatus(status))
                .state(PartialTaskState.builder().build())
                .updatedAt(System.currentTimeMillis())
                .build();
        store.save(terminal);
        cache.invalidate(taskId);
        return merge(taskId);
    }

    @Override
    public Optional<ResumeView> restore(String taskId) {
        return snapshot(taskId)
                .filter(snapshot -> !snapshot.isFinished())
                .map(snapshot -> ResumeViewBuilder.build(snapshot.getMergedState()));
    }

    private Optional<TaskSnapshot> snapshot(String taskId) {
        if (StrUtil.isBlank(taskId)) {
            return Optional.empty();
        }
        var cached = cache.get(taskId);
        if (cached.isPresent()) {
            return cached;
        }
        var partitions = store.findAll(taskId);
        if (partitions.isEmpty()) {
            return Optional.empty();
        }
        var merged = merger.merge(partitions);
        var snapshot = TaskSnapshot.builder()
                .taskId(taskId)
                .mergedState(merged.getState())
                .finished(merged.getState().getStatus() == TaskStatus.SUCCEEDED)
                .updatedAt(merged.getState().getUpdatedAt())
                .build();
        cache.put(snapshot);
        return Optional.of(snapshot);
    }

    private static PartitionStatus toPartitionStatus(TaskStatus status) {
        return switch (status) {
            case SUCCEEDED -> PartitionStatus.COMPLETED;
            case FAILED -> PartitionStatus.FAILED;
            case CANCELLED -> PartitionStatus.CANCELLED;
            case RUNNING -> PartitionStatus.RUNNING;
        };
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
