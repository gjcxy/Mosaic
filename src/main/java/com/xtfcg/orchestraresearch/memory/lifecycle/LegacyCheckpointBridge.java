package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.TaskCheckpoint;
import com.xtfcg.orchestraresearch.memory.TaskCheckpointStore;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Optional;

/**
 * 旧 CHECKPOINT:{conversationId} 只读桥接：转成 ResumeView 供上下文装配，不再写旧键。
 */
@Component
public class LegacyCheckpointBridge {

    private final TaskCheckpointStore store;

    public LegacyCheckpointBridge(TaskCheckpointStore store) {
        this.store = store;
    }

    public Optional<ResumeView> load(String conversationId) {
        var checkpoint = store.find(conversationId);
        if (checkpoint == null || checkpoint.isFinished()
                || checkpoint.getSubTaskChain() == null || checkpoint.getSubTaskChain().isEmpty()) {
            return Optional.empty();
        }
        var chain = new ArrayList<ResumeView.SubTaskSnapshot>();
        for (int i = 0; i < checkpoint.getSubTaskChain().size(); i++) {
            var snapshot = checkpoint.getSubTaskChain().get(i);
            chain.add(ResumeView.SubTaskSnapshot.builder()
                    .agent(snapshot.getAgent())
                    .subTask(snapshot.getSubTask())
                    .maxStep(snapshot.getMaxStep())
                    .result(snapshot.getResult())
                    .ordinal(i)
                    .status(i < checkpoint.getExecutedIndex()
                            ? PartitionStatus.COMPLETED : PartitionStatus.RUNNING)
                    .build());
        }
        return Optional.of(ResumeView.builder()
                .targetTask(checkpoint.getTargetTask())
                .subTaskChain(chain)
                .executedIndex(checkpoint.getExecutedIndex())
                .finished(false)
                .updatedAt(checkpoint.getUpdatedAt())
                .build());
    }
}
