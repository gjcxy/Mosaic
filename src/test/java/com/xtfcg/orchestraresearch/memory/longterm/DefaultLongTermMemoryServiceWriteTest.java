package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryKey;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultLongTermMemoryServiceWriteTest {

    private LongTermMemoryStore store;
    private MemoryEmbeddingPort embeddingPort;
    private LongTermMemoryProperties props;
    private DefaultLongTermMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        embeddingPort = mock(MemoryEmbeddingPort.class);
        props = new LongTermMemoryProperties();
        service = new DefaultLongTermMemoryService(store, embeddingPort, props);
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.TOOL_RESULT).ref("s1").observedAt(1L).build();
    }

    private static MemoryCandidate candidate(MemoryType type) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(type)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey(type == MemoryType.EPISODIC ? null : "market.size")
                .value(type == MemoryType.EPISODIC ? null : "增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(type == MemoryType.EPISODIC
                        ? MemorySource.REPORT_ARTIFACT : MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(2000L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static MemoryRecord current(MemorySource source, double confidence, long validFrom) {
        return MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("旧值")
                .confidence(confidence)
                .source(source)
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(validFrom)
                .updatedAt(validFrom)
                .build();
    }

    private static AdmissionDecision accepted() {
        return AdmissionDecision.builder()
                .candidateId("cand-1").accepted(true)
                .outcome(AdmissionOutcome.ACCEPT).reason("全部规则通过").decidedAt(1L).build();
    }

    private static AdmissionDecision rejected() {
        return AdmissionDecision.builder()
                .candidateId("cand-1").accepted(false)
                .outcome(AdmissionOutcome.REJECT).reason("来源不可信").decidedAt(1L).build();
    }

    @Test
    void disabledOrRejectedOrPreferenceIsPolicyRejected() {
        props.setEnabled(false);
        assertThat(service.apply(candidate(MemoryType.SEMANTIC), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.REJECTED_POLICY);
        props.setEnabled(true);
        assertThat(service.apply(candidate(MemoryType.SEMANTIC), rejected()).getOutcome())
                .isEqualTo(WriteOutcome.REJECTED_POLICY);
        assertThat(service.apply(candidate(MemoryType.PREFERENCE), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.REJECTED_POLICY);
        verifyNoInteractions(store, embeddingPort);
    }

    @Test
    void semanticInsertWritesRecordAndInsertAudit() {
        when(store.findActiveSemantic(any(MemoryKey.class))).thenReturn(Optional.empty());
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f, 0.2f});
        when(store.insertRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            MemoryRecord record = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(2);
            record.setId(10L);
            audit.setMemoryId(10L);
            audit.setAuditId(20L);
            return record;
        });

        var result = service.apply(candidate(MemoryType.SEMANTIC), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        assertThat(result.getMemoryId()).isEqualTo(10L);
        assertThat(result.getVersion()).isEqualTo(1);
        assertThat(result.getAuditId()).isEqualTo(20L);

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertRecordWithAudit(any(), any(), auditCaptor.capture());
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("增长 30%");
        assertThat(auditCaptor.getValue().getMemoryType()).isEqualTo(MemoryType.SEMANTIC);
    }

    @Test
    void semanticConflictWinnerUpdatesWithAudit() {
        when(store.findActiveSemantic(any(MemoryKey.class)))
                .thenReturn(Optional.of(current(MemorySource.VERIFIED_TOOL, 0.9, 100L)));
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f});
        when(store.updateRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(21L);
            return true;
        });

        var result = service.apply(candidate(MemoryType.SEMANTIC), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        assertThat(result.getMemoryId()).isEqualTo(10L);
        assertThat(result.getVersion()).isEqualTo(2);
        assertThat(result.getAuditId()).isEqualTo(21L);
        verify(store, never()).insertRecordWithAudit(any(), any(), any());
    }

    @Test
    void semanticConflictLoserWritesRejectAudit() {
        when(store.findActiveSemantic(any(MemoryKey.class)))
                .thenReturn(Optional.of(current(MemorySource.USER_EXPLICIT, 0.9, 100L)));
        when(store.insertAudit(any())).thenReturn(30L);

        var result = service.apply(candidate(MemoryType.SEMANTIC), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.REJECTED_CONFLICT);
        assertThat(result.getMemoryId()).isEqualTo(10L);
        assertThat(result.getAuditId()).isEqualTo(30L);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertAudit(auditCaptor.capture());
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(auditCaptor.getValue().getOldValue()).isEqualTo("旧值");
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("增长 30%");
        verify(store, never()).insertRecordWithAudit(any(), any(), any());
        verify(store, never()).updateRecordWithAudit(any(), any(), any());
    }

    @Test
    void episodicInsertAndDuplicate() {
        when(store.findEpisodicByTaskId("task-1")).thenReturn(Optional.empty());
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f});
        when(store.insertRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            MemoryRecord record = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(2);
            record.setId(11L);
            audit.setAuditId(31L);
            return record;
        });

        var inserted = service.apply(candidate(MemoryType.EPISODIC), accepted());
        assertThat(inserted.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        assertThat(inserted.getMemoryId()).isEqualTo(11L);

        when(store.findEpisodicByTaskId("task-1")).thenReturn(Optional.of(
                MemoryRecord.builder().id(11L).version(1).status(MemoryStatus.ACTIVE).build()));
        var duplicate = service.apply(candidate(MemoryType.EPISODIC), accepted());
        assertThat(duplicate.getOutcome()).isEqualTo(WriteOutcome.DUPLICATE);
        assertThat(duplicate.getMemoryId()).isEqualTo(11L);
        verify(store, times(1)).insertRecordWithAudit(any(), any(), any());
    }

    @Test
    void embeddingEmptyOrStoreFailureReturnsFailed() {
        when(store.findActiveSemantic(any(MemoryKey.class))).thenReturn(Optional.empty());
        when(embeddingPort.embed(anyString())).thenReturn(new float[0]);

        assertThat(service.apply(candidate(MemoryType.SEMANTIC), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.FAILED);

        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f});
        when(store.insertRecordWithAudit(any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThat(service.apply(candidate(MemoryType.SEMANTIC), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.FAILED);
    }

    @Test
    void auditRejectionWritesRejectAudit() {
        when(store.insertAudit(any())).thenReturn(40L);

        var auditId = service.auditRejection(candidate(MemoryType.SEMANTIC), rejected());

        assertThat(auditId).isEqualTo(40L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertAudit(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(captor.getValue().getCandidateId()).isEqualTo("cand-1");
        assertThat(captor.getValue().getMemoryId()).isNull();
        assertThat(captor.getValue().getReason()).isEqualTo("来源不可信");
    }

    @Test
    void auditRejectionSkipsAcceptedCandidates() {
        assertThat(service.auditRejection(candidate(MemoryType.SEMANTIC), accepted())).isNull();
        verifyNoInteractions(store);
    }
}
