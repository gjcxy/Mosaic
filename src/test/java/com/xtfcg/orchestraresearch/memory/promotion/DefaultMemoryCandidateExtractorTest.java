package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultMemoryCandidateExtractorTest {

    private DefaultMemoryCandidateExtractor extractor;

    @BeforeEach
    void setUp() {
        extractor = new DefaultMemoryCandidateExtractor();
    }

    private static TaskState taskState(String taskId, String conversationId) {
        return TaskState.builder()
                .identity(TaskIdentity.builder()
                        .conversationId(conversationId).taskId(taskId).build())
                .goal("调研新能源汽车")
                .build();
    }

    private static SessionState session() {
        return SessionState.builder()
                .conversationId("conv-1")
                .lastTaskId("task-1")
                .build();
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("依据").observedAt(1L).build();
    }

    @Test
    void extractsAndNormalizesModelCandidates() {
        var original = MemoryCandidate.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("attacker")
                .memoryKey("market.size")
                .value("增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence()))
                .temporary(false)
                .build();
        var outcome = TaskOutcome.builder().modelCandidates(List.of(original)).build();

        var result = extractor.extract(outcome, taskState("task-1", "conv-1"), session());

        assertThat(result).hasSize(1);
        var candidate = result.get(0);
        assertThat(candidate.getCandidateId()).isEqualTo("task-1:model:0");
        assertThat(candidate.getOriginTaskId()).isEqualTo("task-1");
        assertThat(candidate.getOriginConversationId()).isEqualTo("conv-1");
        assertThat(candidate.getOwnerKey()).isEqualTo("conv-1");
        assertThat(candidate.getObservedAt()).isPositive();
        assertThat(original.getCandidateId()).isNull();
        assertThat(original.getOwnerKey()).isEqualTo("attacker");
    }

    @Test
    void extractsSemanticCandidatesFromFacts() {
        var fact = TaskState.Fact.builder()
                .key("market.size")
                .text("2026 年销量增长 30%")
                .evidenceRefs(List.of(evidence()))
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .observedAt(2L)
                .build();
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .goal("调研")
                .facts(List.of(fact))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(), task, session());

        assertThat(result).hasSize(1);
        var candidate = result.get(0);
        assertThat(candidate.getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(candidate.getMemoryKey()).isEqualTo("market.size");
        assertThat(candidate.getValue()).isEqualTo("2026 年销量增长 30%");
        assertThat(candidate.getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
        assertThat(candidate.getCandidateId()).isEqualTo("task-1:fact:0");
        assertThat(candidate.getScope()).isEqualTo(MemoryScope.CONVERSATION);
        assertThat(candidate.getOwnerKey()).isEqualTo("conv-1");
    }

    @Test
    void extractsEpisodicCandidateFromResult() {
        var artifact = EvidenceRef.builder()
                .kind(EvidenceKind.REPORT).ref("artifact://r1").observedAt(3L).build();
        var outcome = TaskOutcome.builder()
                .finalResult("报告正文")
                .artifactRefs(List.of(artifact))
                .build();

        var result = extractor.extract(outcome, taskState("task-1", "conv-1"), session());

        assertThat(result).hasSize(1);
        var candidate = result.get(0);
        assertThat(candidate.getType()).isEqualTo(MemoryType.EPISODIC);
        assertThat(candidate.getSummary()).isEqualTo("报告正文");
        assertThat(candidate.getOriginTaskId()).isEqualTo("task-1");
        assertThat(candidate.getEvidence()).containsExactly(artifact);
        assertThat(candidate.getCandidateId()).isEqualTo("task-1:episode:0");
        assertThat(candidate.getConfidence()).isEqualTo(1.0);
        assertThat(candidate.getSource()).isEqualTo(MemorySource.REPORT_ARTIFACT);
    }

    @Test
    void episodicFallsBackToReportEvidenceWhenNoArtifacts() {
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .goal("调研新能源汽车")
                .build();

        var result = extractor.extract(
                TaskOutcome.builder().finalResult("报告正文").build(), task, session());

        assertThat(result).hasSize(1);
        var evidence = result.get(0).getEvidence().get(0);
        assertThat(evidence.getKind()).isEqualTo(EvidenceKind.REPORT);
        assertThat(evidence.getRef()).isEqualTo("task-1");
    }

    @Test
    void extractsPreferenceCandidatesFromExplicitConstraints() {
        var normal = TaskState.Constraint.builder()
                .id("c1").text("以后报告都用中文")
                .source(MemorySource.USER_EXPLICIT)
                .evidenceRefs(List.of(evidence()))
                .temporary(false).observedAt(4L)
                .build();
        var temporary = TaskState.Constraint.builder()
                .id("c2").text("这次用英文")
                .source(MemorySource.USER_EXPLICIT)
                .evidenceRefs(List.of(evidence()))
                .temporary(true).observedAt(5L)
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .lastTaskId("task-1")
                .activeConstraints(List.of(normal, temporary))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(),
                taskState("task-1", "conv-1"), session);

        assertThat(result).hasSize(2);
        assertThat(result).allSatisfy(candidate -> {
            assertThat(candidate.getType()).isEqualTo(MemoryType.PREFERENCE);
            assertThat(candidate.getSource()).isEqualTo(MemorySource.USER_EXPLICIT);
            assertThat(candidate.getMemoryKey()).startsWith("constraint:");
            assertThat(candidate.getConfidence()).isEqualTo(1.0);
        });
        assertThat(result.get(0).isTemporary()).isFalse();
        assertThat(result.get(1).isTemporary()).isTrue();
    }

    @Test
    void skipsNonExplicitConstraints() {
        var inferred = TaskState.Constraint.builder()
                .id("c1").text("用中文")
                .source(MemorySource.MODEL_INFERENCE)
                .temporary(false).observedAt(1L)
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .activeConstraints(List.of(inferred))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(),
                taskState("task-1", "conv-1"), session);

        assertThat(result).isEmpty();
    }

    @Test
    void usesSessionFallbacksWhenIdentityMissing() {
        var task = TaskState.builder().goal("调研").build();
        var session = SessionState.builder()
                .conversationId("conv-9")
                .lastTaskId("task-9")
                .build();
        var modelCandidate = MemoryCandidate.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .memoryKey("k").value("v").summary("v")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false)
                .build();

        var result = extractor.extract(
                TaskOutcome.builder().modelCandidates(List.of(modelCandidate)).build(), task, session);

        assertThat(result.get(0).getOriginTaskId()).isEqualTo("task-9");
        assertThat(result.get(0).getOriginConversationId()).isEqualTo("conv-9");
        assertThat(result.get(0).getOwnerKey()).isEqualTo("conv-9");
    }

    @Test
    void resolvesGlobalOwnerKeysServerSide() {
        var preference = MemoryCandidate.builder()
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("attacker")
                .memoryKey("report.language").value("中文").summary("中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence())).temporary(false)
                .build();
        var semantic = MemoryCandidate.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("attacker")
                .memoryKey("k").value("v").summary("v")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false)
                .build();

        var result = extractor.extract(
                TaskOutcome.builder().modelCandidates(List.of(preference, semantic)).build(),
                taskState("task-1", "conv-1"), session());

        assertThat(result.get(0).getOwnerKey()).isEqualTo("conv-1");
        assertThat(result.get(1).getOwnerKey()).isEqualTo("global");
    }

    @Test
    void skipsBlankFactsAndConstraints() {
        var blankFact = TaskState.Fact.builder().key("k").text(" ").confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL).build();
        var blankConstraint = TaskState.Constraint.builder().id("c1").text(" ")
                .source(MemorySource.USER_EXPLICIT).build();
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .facts(List.of(blankFact))
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .activeConstraints(List.of(blankConstraint))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(), task, session);

        assertThat(result).isEmpty();
    }

    @Test
    void nullInputsProduceEmptyList() {
        assertThat(extractor.extract(null, null, null)).isEmpty();
    }
}
