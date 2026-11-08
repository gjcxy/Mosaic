package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemorySnapshotCacheTest {

    @Test
    void putGetAndInvalidate() {
        var cache = new WorkingMemorySnapshotCache();
        var snapshot = TaskSnapshot.builder()
                .taskId("task-1")
                .mergedState(TaskState.builder().build())
                .updatedAt(1L)
                .build();

        cache.put(snapshot);
        assertThat(cache.get("task-1")).contains(snapshot);

        cache.invalidate("task-1");
        assertThat(cache.get("task-1")).isEmpty();
    }
}
