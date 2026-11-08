package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.promotion.AdmissionService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class MemoryDemoServiceTest {

    private AdmissionService admissionService;
    private MemoryDemoService service;

    @BeforeEach
    void setUp() {
        admissionService = mock(AdmissionService.class);
        service = new MemoryDemoService(
                new WorkingMemoryMerger(new WorkingMemoryProperties()), admissionService);
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("依据").observedAt(1L).build();
    }

    private static MemoryCandidate semantic(String value, MemorySource source, double confidence,
                                            long observedAt) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value(value)
                .summary(value)
                .confidence(confidence)
                .source(source)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(observedAt)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    @Test
    void mergeUsesDeterministicMerger() {
        var root = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("root").build())
                .round(0).ordinal(0).seq(1).status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("目标").build())
                .updatedAt(1L).build();

        var result = service.merge(List.of(root));

        assertThat(result.getState().getGoal()).isEqualTo("目标");
        assertThat(result.getMergedGroupIds()).containsExactly("root");
    }

    @Test
    void promotionEvaluatesEveryCandidateAndSkipsNulls() {
        var first = semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 1L);
        var second = semantic("旧值", MemorySource.VERIFIED_TOOL, 0.9, 2L);
        var session = SessionState.builder().conversationId("conv-1").build();
        when(admissionService.evaluate(first, session)).thenReturn(decision("cand-1", true));
        when(admissionService.evaluate(second, session)).thenReturn(decision("cand-1", false));

        var result = service.promote(Arrays.asList(first, null, second), session);

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.acceptedCandidates()).containsExactly(first);
    }

    @Test
    void promotionUsesEmptySessionWhenMissing() {
        var candidate = semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 1L);
        when(admissionService.evaluate(eq(candidate), any(SessionState.class)))
                .thenReturn(decision("cand-1", true));

        service.promote(List.of(candidate), null);

        verify(admissionService).evaluate(eq(candidate), any(SessionState.class));
    }

    @Test
    void conflictWithoutCurrentValueIsInsert() {
        var result = service.conflict(null, semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 10L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).isEqualTo("无当前值");
        assertThat(result.auditEntry().getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(result.persisted()).isFalse();
    }

    @Test
    void conflictLosingCandidateIsReject() {
        var current = MemoryRecord.builder()
                .id(10L).value("旧值").source(MemorySource.USER_EXPLICIT)
                .confidence(0.9).validFrom(20L).build();

        var result = service.conflict(current,
                semantic("新值", MemorySource.VERIFIED_TOOL, 0.99, 30L));

        assertThat(result.candidateWins()).isFalse();
        assertThat(result.reason()).isEqualTo("来源可信度低于当前值");
        assertThat(result.auditEntry().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(result.auditEntry().getMemoryId()).isEqualTo(10L);
    }

    @Test
    void conflictWinningCandidateIsUpdate() {
        var current = MemoryRecord.builder()
                .id(10L).value("旧值").source(MemorySource.VERIFIED_TOOL)
                .confidence(0.9).validFrom(10L).build();

        var result = service.conflict(current,
                semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 20L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).isEqualTo("观察时间更新");
        assertThat(result.auditEntry().getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(result.auditEntry().getOldValue()).isEqualTo("旧值");
        assertThat(result.auditEntry().getNewValue()).isEqualTo("新值");
    }

    private static AdmissionDecision decision(String candidateId, boolean accepted) {
        return AdmissionDecision.builder()
                .candidateId(candidateId)
                .accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .reason("测试")
                .decidedAt(1L)
                .build();
    }
}
