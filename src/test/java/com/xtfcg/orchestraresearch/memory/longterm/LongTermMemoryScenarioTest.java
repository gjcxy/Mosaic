package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryKey;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteOutcome;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceKey;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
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
import com.xtfcg.orchestraresearch.memory.config.PreferenceProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import com.xtfcg.orchestraresearch.memory.storage.PreferenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 设计稿 §8.7 的四类演示：低可信新值被拒、同可信新值按时间胜出、偏好更新、审计回放。
 */
class LongTermMemoryScenarioTest {

    private LongTermMemoryStore longTermStore;
    private PreferenceStore preferenceStore;
    private MemoryEmbeddingPort embeddingPort;
    private DefaultLongTermMemoryService longTermService;
    private DefaultPreferenceService preferenceService;

    @BeforeEach
    void setUp() {
        longTermStore = mock(LongTermMemoryStore.class);
        preferenceStore = mock(PreferenceStore.class);
        embeddingPort = mock(MemoryEmbeddingPort.class);
        longTermService = new DefaultLongTermMemoryService(longTermStore, embeddingPort,
                new LongTermMemoryProperties());
        preferenceService = new DefaultPreferenceService(preferenceStore,
                new PreferenceProperties());
        when(longTermStore.isAvailable()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f, 0.2f});
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.TOOL_RESULT).ref("s1").observedAt(1L).build();
    }

    private static MemoryCandidate candidate(MemorySource source, double confidence, long observedAt) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("候选值")
                .summary("候选值")
                .confidence(confidence)
                .source(source)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(observedAt)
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
                .value("当前值")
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

    @Test
    void lowTrustNewValueIsRejectedAndAudited() {
        when(longTermStore.findActiveSemantic(any(MemoryKey.class)))
                .thenReturn(Optional.of(current(MemorySource.USER_EXPLICIT, 0.9, 100L)));
        when(longTermStore.insertAudit(any())).thenReturn(1L);

        var result = longTermService.apply(
                candidate(MemorySource.VERIFIED_TOOL, 0.99, 200L), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.REJECTED_CONFLICT);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(longTermStore).insertAudit(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(captor.getValue().getReason()).contains("来源可信度低于当前值");
    }

    @Test
    void sameTrustNewerObservationWinsAndAuditsUpdate() {
        when(longTermStore.findActiveSemantic(any(MemoryKey.class)))
                .thenReturn(Optional.of(current(MemorySource.VERIFIED_TOOL, 0.9, 100L)));
        when(longTermStore.updateRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(2L);
            return true;
        });

        var result = longTermService.apply(
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 200L), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(longTermStore).updateRecordWithAudit(any(), any(), captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(captor.getValue().getOldValue()).isEqualTo("当前值");
        assertThat(captor.getValue().getNewValue()).isEqualTo("候选值");
    }

    @Test
    void preferenceInsertThenUpdateAndAuditReplay() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-pref")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .memoryKey("report.language")
                .value("中文")
                .summary("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build()))
                .temporary(false)
                .observedAt(100L)
                .originConversationId("conv-1")
                .build();

        when(preferenceStore.findActive(new PreferenceKey(MemoryScope.GLOBAL, "conv-1", "report.language")))
                .thenReturn(Optional.empty());
        when(preferenceStore.insertWithAudit(any(), any())).thenAnswer(invocation -> {
            UserPreference pref = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(1);
            pref.setId(20L);
            audit.setAuditId(3L);
            return pref;
        });

        var inserted = preferenceService.apply(candidate, accepted());
        assertThat(inserted.getOutcome()).isEqualTo(WriteOutcome.INSERTED);

        var existing = UserPreference.builder()
                .id(20L).scope(MemoryScope.GLOBAL).ownerKey("conv-1")
                .prefKey("report.language").prefValue("中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .version(1).status(MemoryStatus.ACTIVE).validFrom(100L).updatedAt(100L)
                .build();
        when(preferenceStore.findActive(new PreferenceKey(MemoryScope.GLOBAL, "conv-1", "report.language")))
                .thenReturn(Optional.of(existing));
        when(preferenceStore.updateWithAudit(any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(4L);
            return true;
        });
        candidate = MemoryCandidate.builder()
                .candidateId("cand-pref")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .memoryKey("report.language")
                .value("英文")
                .summary("英文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build()))
                .temporary(false)
                .observedAt(200L)
                .originConversationId("conv-1")
                .build();

        var updated = preferenceService.apply(candidate, accepted());
        assertThat(updated.getOutcome()).isEqualTo(WriteOutcome.UPDATED);

        var insertAudit = AuditEntry.builder()
                .auditId(3L).memoryType(MemoryType.PREFERENCE).memoryId(20L)
                .memoryKey("report.language").action(AuditAction.INSERT).newValue("中文").build();
        var updateAudit = AuditEntry.builder()
                .auditId(4L).memoryType(MemoryType.PREFERENCE).memoryId(20L)
                .memoryKey("report.language").action(AuditAction.UPDATE)
                .oldValue("中文").newValue("英文").build();
        when(preferenceStore.findAudit(20L)).thenReturn(List.of(insertAudit, updateAudit));

        assertThat(preferenceService.audit(20L))
                .extracting(AuditEntry::getAction)
                .containsExactly(AuditAction.INSERT, AuditAction.UPDATE);
    }

    @Test
    void softDeleteThenAuditReplay() {
        when(longTermStore.findById(new MemoryRef(MemoryType.SEMANTIC, 10L)))
                .thenReturn(Optional.of(current(MemorySource.VERIFIED_TOOL, 0.9, 100L)));
        when(longTermStore.softDeleteRecordWithAudit(eq(10L), anyLong(), any()))
                .thenAnswer(invocation -> {
                    AuditEntry audit = invocation.getArgument(2);
                    audit.setAuditId(5L);
                    return true;
                });

        var result = longTermService.delete(new MemoryRef(MemoryType.SEMANTIC, 10L),
                new DeleteRequest("admin", "用户要求删除", false));

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        var insert = AuditEntry.builder().auditId(1L).memoryType(MemoryType.SEMANTIC)
                .memoryId(10L).action(AuditAction.INSERT).build();
        var delete = AuditEntry.builder().auditId(5L).memoryType(MemoryType.SEMANTIC)
                .memoryId(10L).action(AuditAction.DELETE).build();
        when(longTermStore.findAudit(new MemoryRef(MemoryType.SEMANTIC, 10L)))
                .thenReturn(List.of(insert, delete));

        assertThat(longTermService.audit(new MemoryRef(MemoryType.SEMANTIC, 10L)))
                .extracting(AuditEntry::getAction)
                .containsExactly(AuditAction.INSERT, AuditAction.DELETE);
    }
}
