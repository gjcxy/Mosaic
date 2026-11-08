package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteOutcome;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceKey;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceLoadRequest;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceOwners;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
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
import com.xtfcg.orchestraresearch.memory.config.PreferenceProperties;
import com.xtfcg.orchestraresearch.memory.storage.PreferenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DefaultPreferenceServiceTest {

    private PreferenceStore store;
    private PreferenceProperties props;
    private DefaultPreferenceService service;

    @BeforeEach
    void setUp() {
        store = mock(PreferenceStore.class);
        props = new PreferenceProperties();
        service = new DefaultPreferenceService(store, props);
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("以后报告都用中文").observedAt(1L).build();
    }

    private static MemoryCandidate candidate() {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("conv-1")
                .memoryKey("report.language")
                .value("中文")
                .summary("报告默认中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(200L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static AdmissionDecision accepted() {
        return AdmissionDecision.builder()
                .candidateId("cand-1").accepted(true)
                .outcome(AdmissionOutcome.ACCEPT).reason("全部规则通过").decidedAt(1L).build();
    }

    private static UserPreference preference(long id, MemoryScope scope, String owner, String value) {
        return UserPreference.builder()
                .id(id).scope(scope).ownerKey(owner)
                .prefKey("report.language").prefValue(value)
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .version(1).status(MemoryStatus.ACTIVE).validFrom(100L).updatedAt(200L)
                .build();
    }

    @Test
    void loadDisabledOrBlankReturnsEmpty() {
        props.setEnabled(false);
        assertThat(service.load(new PreferenceLoadRequest("conv-1", null))).isEmpty();
        props.setEnabled(true);
        assertThat(service.load(new PreferenceLoadRequest(" ", null))).isEmpty();
        verifyNoInteractions(store);
    }

    @Test
    void loadPrefersConversationScopeOverGlobal() {
        when(store.loadActive(new PreferenceOwners("conv-1", "conv-1"))).thenReturn(List.of(
                preference(1, MemoryScope.GLOBAL, "conv-1", "英文"),
                preference(2, MemoryScope.CONVERSATION, "conv-1", "中文")));

        var loaded = service.load(new PreferenceLoadRequest("conv-1", null));

        assertThat(loaded).hasSize(1);
        assertThat(loaded.get(0).getPrefValue()).isEqualTo("中文");
    }

    @Test
    void loadResolvesGlobalOwnerByUserIdThenDefaultOwnerThenConversation() {
        when(store.loadActive(any(PreferenceOwners.class))).thenReturn(List.of());

        service.load(new PreferenceLoadRequest("conv-1", "user-9"));
        verify(store).loadActive(new PreferenceOwners("conv-1", "user-9"));

        props.setDefaultOwner("single-user");
        service.load(new PreferenceLoadRequest("conv-1", null));
        verify(store).loadActive(new PreferenceOwners("conv-1", "single-user"));

        props.setDefaultOwner("");
        service.load(new PreferenceLoadRequest("conv-1", null));
        verify(store, times(1)).loadActive(new PreferenceOwners("conv-1", "conv-1"));
    }

    @Test
    void applyInsertsPreferenceAndAudit() {
        when(store.findActive(new PreferenceKey(MemoryScope.GLOBAL, "conv-1", "report.language")))
                .thenReturn(Optional.empty());
        when(store.insertWithAudit(any(), any())).thenAnswer(invocation -> {
            UserPreference pref = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(1);
            pref.setId(20L);
            audit.setAuditId(30L);
            return pref;
        });

        var result = service.apply(candidate(), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        assertThat(result.getMemoryId()).isEqualTo(20L);
        assertThat(result.getAuditId()).isEqualTo(30L);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertWithAudit(any(), auditCaptor.capture());
        assertThat(auditCaptor.getValue().getMemoryType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("中文");
    }

    @Test
    void applyUpdatesExistingPreference() {
        when(store.findActive(new PreferenceKey(MemoryScope.GLOBAL, "conv-1", "report.language")))
                .thenReturn(Optional.of(preference(20L, MemoryScope.GLOBAL, "conv-1", "英文")));
        when(store.updateWithAudit(any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(31L);
            return true;
        });

        var result = service.apply(candidate(), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        assertThat(result.getMemoryId()).isEqualTo(20L);
        assertThat(result.getVersion()).isEqualTo(2);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).updateWithAudit(any(), auditCaptor.capture());
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(auditCaptor.getValue().getOldValue()).isEqualTo("英文");
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("中文");
    }

    @Test
    void applyRejectsWrongTypeOrTemporaryOrNonExplicit() {
        var wrongType = candidate();
        wrongType.setType(MemoryType.SEMANTIC);
        assertThat(service.apply(wrongType, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        var temporary = candidate();
        temporary.setTemporary(true);
        assertThat(service.apply(temporary, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        var inferred = candidate();
        inferred.setSource(MemorySource.MODEL_INFERENCE);
        assertThat(service.apply(inferred, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        var project = candidate();
        project.setScope(MemoryScope.PROJECT);
        assertThat(service.apply(project, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        verifyNoInteractions(store);
    }

    @Test
    void applyStoreFailureReturnsFailed() {
        when(store.findActive(any(PreferenceKey.class))).thenReturn(Optional.empty());
        when(store.insertWithAudit(any(), any()))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(service.apply(candidate(), accepted()).getOutcome()).isEqualTo(WriteOutcome.FAILED);
    }

    @Test
    void deleteSoftAndPurgeWriteAudit() {
        when(store.findById(20L)).thenReturn(Optional.of(
                preference(20L, MemoryScope.GLOBAL, "conv-1", "中文")));
        when(store.softDeleteWithAudit(eq(20L), anyLong(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(40L);
            return true;
        });
        when(store.purgeWithAudit(eq(20L), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(41L);
            return true;
        });

        var soft = service.delete(20L, new DeleteRequest("admin", "用户要求删除", false));
        var purge = service.delete(20L, new DeleteRequest("admin", "物理删除", true));

        assertThat(soft.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        assertThat(soft.getAuditId()).isEqualTo(40L);
        assertThat(purge.getOutcome()).isEqualTo(DeleteOutcome.PURGED);
        assertThat(purge.getAuditId()).isEqualTo(41L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).softDeleteWithAudit(eq(20L), anyLong(), captor.capture());
        assertThat(captor.getValue().getMemoryType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.DELETE);
    }

    @Test
    void deleteNotFoundAndAuditDelegation() {
        assertThat(service.delete(99L, new DeleteRequest("admin", "x", false)).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);

        var audit = AuditEntry.builder()
                .auditId(50L).memoryType(MemoryType.PREFERENCE).action(AuditAction.UPDATE).build();
        when(store.findAudit(20L)).thenReturn(List.of(audit));
        assertThat(service.audit(20L)).containsExactly(audit);
    }

    @Test
    void queryDelegatesUnlessDisabled() {
        var preference = preference(1, MemoryScope.GLOBAL, "user-1", "中文");
        when(store.queryActive(new PreferenceQuery(MemoryScope.GLOBAL, "user-1")))
                .thenReturn(List.of(preference));

        assertThat(service.query(new PreferenceQuery(MemoryScope.GLOBAL, "user-1")))
                .containsExactly(preference);

        props.setEnabled(false);
        assertThat(service.query(new PreferenceQuery(MemoryScope.GLOBAL, "user-1"))).isEmpty();
        verify(store, times(1)).queryActive(new PreferenceQuery(MemoryScope.GLOBAL, "user-1"));
    }

    @Test
    void applyResolvesGlobalOwnerByUserIdBeforeDefaults() {
        var candidate = candidate();
        candidate.setUserId("user-9");
        props.setDefaultOwner("single-user");
        when(store.findActive(new PreferenceKey(MemoryScope.GLOBAL, "user-9", "report.language")))
                .thenReturn(Optional.empty());
        when(store.insertWithAudit(any(), any())).thenAnswer(invocation -> {
            UserPreference preference = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(1);
            preference.setId(20L);
            audit.setAuditId(30L);
            return preference;
        });

        var result = service.apply(candidate, accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        verify(store).findActive(new PreferenceKey(MemoryScope.GLOBAL, "user-9", "report.language"));
        var preferenceCaptor = ArgumentCaptor.forClass(UserPreference.class);
        verify(store).insertWithAudit(preferenceCaptor.capture(), any());
        assertThat(preferenceCaptor.getValue().getOwnerKey()).isEqualTo("user-9");
    }
}
