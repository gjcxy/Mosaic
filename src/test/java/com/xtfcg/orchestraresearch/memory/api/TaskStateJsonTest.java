package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.EntityType;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.api.working.TodoStatus;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TaskStateJsonTest {

    @Test
    void jsonRoundTripPreservesStructuredState() {
        var original = TaskState.builder()
                .identity(TaskIdentity.builder()
                        .conversationId("conv-1")
                        .taskId("task-1")
                        .build())
                .goal("调研新能源汽车市场")
                .constraints(List.of(TaskState.Constraint.builder()
                        .id("c1")
                        .text("报告用中文")
                        .source(MemorySource.USER_EXPLICIT)
                        .evidenceRefs(List.of(EvidenceRef.builder()
                                .kind(EvidenceKind.MESSAGE)
                                .ref("msg-1")
                                .quote("以后报告都用中文")
                                .observedAt(1L)
                                .build()))
                        .temporary(false)
                        .observedAt(2L)
                        .build()))
                .plan(List.of(TaskState.PlanItem.builder()
                        .id("p1")
                        .agent("researcherAgent")
                        .description("采集数据")
                        .status(PlanItemStatus.DONE)
                        .dependsOn(List.of())
                        .resultRef("artifact://a1")
                        .round(1)
                        .ordinal(0)
                        .maxStep(4)
                        .groupId("solo#0")
                        .build()))
                .toolResults(List.of(TaskState.ToolResultRef.builder()
                        .stepId("s1")
                        .tool("rag")
                        .status("SUCCESS")
                        .summary("命中 3 条")
                        .artifactRef("artifact://a1")
                        .observedAt(3L)
                        .build()))
                .todos(List.of(TaskState.Todo.builder()
                        .id("t1")
                        .text("补充数据")
                        .status(TodoStatus.PENDING)
                        .build()))
                .facts(List.of(TaskState.Fact.builder()
                        .key("market:size")
                        .text("2026 年销量增长 30%")
                        .evidenceRefs(List.of(EvidenceRef.builder()
                                .kind(EvidenceKind.TOOL_RESULT)
                                .ref("s1")
                                .observedAt(4L)
                                .build()))
                        .confidence(0.9)
                        .source(MemorySource.VERIFIED_TOOL)
                        .observedAt(5L)
                        .build()))
                .entities(List.of(TaskState.Entity.builder()
                        .key("ORG:acme")
                        .type(EntityType.ORGANIZATION)
                        .name("Acme")
                        .attributes(Map.of("ticker", "ACME"))
                        .evidenceRefs(List.of(EvidenceRef.builder()
                                .kind(EvidenceKind.REPORT)
                                .ref("r1")
                                .observedAt(6L)
                                .build()))
                        .confidence(0.8)
                        .source(MemorySource.VERIFIED_TOOL)
                        .firstSeenRound(1)
                        .updatedAt(7L)
                        .build()))
                .openQuestions(List.of("政策补贴是否延续？"))
                .rollingSummary("已完成采集，待分析")
                .status(TaskStatus.RUNNING)
                .step(2)
                .createdAt(10L)
                .updatedAt(20L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), TaskState.class);

        assertThat(restored.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(restored.getIdentity().getConversationId()).isEqualTo("conv-1");
        assertThat(restored.getIdentity().getTaskId()).isEqualTo("task-1");
        assertThat(restored.getGoal()).isEqualTo("调研新能源汽车市场");
        assertThat(restored.getConstraints()).hasSize(1);
        assertThat(restored.getConstraints().get(0).getSource()).isEqualTo(MemorySource.USER_EXPLICIT);
        assertThat(restored.getPlan().get(0).getStatus()).isEqualTo(PlanItemStatus.DONE);
        assertThat(restored.getPlan().get(0).getMaxStep()).isEqualTo(4);
        assertThat(restored.getPlan().get(0).getGroupId()).isEqualTo("solo#0");
        assertThat(restored.getToolResults().get(0).getArtifactRef()).isEqualTo("artifact://a1");
        assertThat(restored.getTodos().get(0).getStatus()).isEqualTo(TodoStatus.PENDING);
        assertThat(restored.getFacts().get(0).getConfidence()).isEqualTo(0.9);
        assertThat(restored.getEntities().get(0).getAttributes()).containsEntry("ticker", "ACME");
        assertThat(restored.getEntities().get(0).getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
        assertThat(restored.getOpenQuestions()).containsExactly("政策补贴是否延续？");
        assertThat(restored.getRollingSummary()).isEqualTo("已完成采集，待分析");
        assertThat(restored.getStatus()).isEqualTo(TaskStatus.RUNNING);
        assertThat(restored.getStep()).isEqualTo(2);
        assertThat(restored.getCreatedAt()).isEqualTo(10L);
        assertThat(restored.getUpdatedAt()).isEqualTo(20L);
    }
}
