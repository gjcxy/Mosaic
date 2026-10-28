package com.xtfcg.orchestraresearch.memory.working;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
class WorkingMemorySnapshotCache {

    private final ConcurrentHashMap<String, TaskSnapshot> cache = new ConcurrentHashMap<>();

    public Optional<TaskSnapshot> get(String taskId) {
        return taskId == null ? Optional.empty() : Optional.ofNullable(cache.get(taskId));
    }

    public void put(TaskSnapshot snapshot) {
        if (snapshot != null && snapshot.getTaskId() != null) {
            cache.put(snapshot.getTaskId(), snapshot);
        }
    }

    public void invalidate(String taskId) {
        if (taskId != null) {
            cache.remove(taskId);
        }
    }

    public void clear() {
        cache.clear();
    }
}
