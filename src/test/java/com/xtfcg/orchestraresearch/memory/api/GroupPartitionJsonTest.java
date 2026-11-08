package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.working.EntityType;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GroupPartitionJsonTest {

    @Test
    void jsonRoundTripPreservesPartitionAndPartialState() {
        var partial = PartialTaskState.builder()
                .constraintsAdd(List.of(TaskState.Constraint.builder()
                        .id("c1")
                        .text("报告用中文")
                        .source(MemorySource.USER_EXPLICIT)
                        .observedAt(1L)
                        .build()))
                .toolResultsAdd(List.of(TaskState.ToolResultRef.builder()
                        .stepId("s1")
                        .tool("search")
                        .status("SUCCESS")
                        .summary("命中 2 条")
                        .observedAt(2L)
                        .build()))
                .entitiesUpsert(List.of(TaskState.Entity.builder()
                        .key("METRIC:growth")
                        .type(EntityType.METRIC)
                        .name("增长率")
                        .attributes(java.util.Map.of("value", "30%"))
                        .confidence(0.9)
                        .firstSeenRound(1)
                        .updatedAt(3L)
                        .build()))
                .rollingSummary("采集完成")
                .build();

        var original = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1")
                        .taskId("task-1")
                        .groupId("batch-1#0")
                        .build())
                .batchId("batch-1")
                .ordinal(1)
                .writer("researcherAgent")
                .round(2)
                .seq(3L)
                .status(PartitionStatus.COMPLETED)
                .state(partial)
                .updatedAt(4L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), GroupPartition.class);

        assertThat(restored.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(restored.getIdentity().getGroupId()).isEqualTo("batch-1#0");
        assertThat(restored.getBatchId()).isEqualTo("batch-1");
        assertThat(restored.getOrdinal()).isEqualTo(1);
        assertThat(restored.getWriter()).isEqualTo("researcherAgent");
        assertThat(restored.getRound()).isEqualTo(2);
        assertThat(restored.getSeq()).isEqualTo(3L);
        assertThat(restored.getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(restored.getState().getConstraintsAdd().get(0).getSource()).isEqualTo(MemorySource.USER_EXPLICIT);
        assertThat(restored.getState().getToolResultsAdd().get(0).getStepId()).isEqualTo("s1");
        assertThat(restored.getState().getEntitiesUpsert().get(0).getAttributes()).containsEntry("value", "30%");
        assertThat(restored.getState().getRollingSummary()).isEqualTo("采集完成");
        assertThat(restored.getUpdatedAt()).isEqualTo(4L);
    }
}
