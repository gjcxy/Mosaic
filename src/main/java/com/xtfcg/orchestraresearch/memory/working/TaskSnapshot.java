package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 工作记忆内部缓存：不属于对外契约，不得出现在 memory.api / REST / DTO 中。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
class TaskSnapshot {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private String taskId;
    private TaskState mergedState;
    private boolean finished;
    private long updatedAt;
}
