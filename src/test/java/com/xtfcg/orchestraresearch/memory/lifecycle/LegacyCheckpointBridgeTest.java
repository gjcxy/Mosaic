package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.TaskCheckpoint;
import com.xtfcg.orchestraresearch.memory.TaskCheckpointStore;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LegacyCheckpointBridgeTest {

    private TaskCheckpointStore store;
    private LegacyCheckpointBridge bridge;

    @BeforeEach
    void setUp() {
        store = mock(TaskCheckpointStore.class);
        bridge = new LegacyCheckpointBridge(store);
    }

    private static TaskCheckpoint checkpoint(boolean finished, int executedIndex) {
        var done = new TaskCheckpoint.SubTaskSnapshot();
        done.setAgent("researcherAgent");
        done.setSubTask("采集");
        done.setMaxStep(4);
        done.setResult("采集完成");
        var pending = new TaskCheckpoint.SubTaskSnapshot();
        pending.setAgent("analystAgent");
        pending.setSubTask("分析");
        pending.setMaxStep(4);
        var checkpoint = new TaskCheckpoint();
        checkpoint.setTargetTask("调研新能源汽车");
        checkpoint.setSubTaskChain(List.of(done, pending));
        checkpoint.setExecutedIndex(executedIndex);
        checkpoint.setFinished(finished);
        checkpoint.setUpdatedAt(100L);
        return checkpoint;
    }

    @Test
    void mapsUnfinishedCheckpointToResumeView() {
        when(store.find("conv-1")).thenReturn(checkpoint(false, 1));

        var view = bridge.load("conv-1").orElseThrow();

        assertThat(view.getTargetTask()).isEqualTo("调研新能源汽车");
        assertThat(view.getSubTaskChain()).hasSize(2);
        assertThat(view.getSubTaskChain().get(0).getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(view.getSubTaskChain().get(1).getStatus()).isEqualTo(PartitionStatus.RUNNING);
        assertThat(view.getSubTaskChain().get(1).getOrdinal()).isEqualTo(1);
        assertThat(view.getExecutedIndex()).isEqualTo(1);
        assertThat(view.isFinished()).isFalse();
        assertThat(view.getUpdatedAt()).isEqualTo(100L);
    }

    @Test
    void finishedOrMissingOrEmptyCheckpointIsIgnored() {
        when(store.find("finished")).thenReturn(checkpoint(true, 2));
        when(store.find("missing")).thenReturn(null);
        var empty = new TaskCheckpoint();
        empty.setSubTaskChain(List.of());
        when(store.find("empty")).thenReturn(empty);

        assertThat(bridge.load("finished")).isEmpty();
        assertThat(bridge.load("missing")).isEmpty();
        assertThat(bridge.load("empty")).isEmpty();
    }
}
