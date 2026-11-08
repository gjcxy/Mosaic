package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteOutcome;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DefaultLongTermMemoryServiceReadDeleteTest {

    private LongTermMemoryStore store;
    private DefaultLongTermMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        service = new DefaultLongTermMemoryService(store, mock(MemoryEmbeddingPort.class),
                new LongTermMemoryProperties());
    }

    private static MemoryRecord record() {
        return MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(100L)
                .updatedAt(200L)
                .build();
    }

    @Test
    void getAndQueryOnlyAcceptBusinessTypes() {
        when(store.findById(new MemoryRef(MemoryType.SEMANTIC, 10L))).thenReturn(Optional.of(record()));
        assertThat(service.get(new MemoryRef(MemoryType.SEMANTIC, 10L))).isPresent();
        assertThat(service.get(new MemoryRef(MemoryType.PREFERENCE, 10L))).isEmpty();
        assertThat(service.get(new MemoryRef(MemoryType.SEMANTIC, 0L))).isEmpty();

        var query = MemoryQuery.builder().type(MemoryType.SEMANTIC).build();
        when(store.query(query)).thenReturn(List.of(record()));
        assertThat(service.query(query)).hasSize(1);
        assertThat(service.query(MemoryQuery.builder().type(MemoryType.PREFERENCE).build())).isEmpty();
        assertThat(service.query(null)).isEmpty();
    }

    @Test
    void auditSupportsPreferenceAndRejectsInvalidInput() {
        var audit = AuditEntry.builder().auditId(20L).memoryType(MemoryType.PREFERENCE).build();
        when(store.findAudit(new MemoryRef(MemoryType.PREFERENCE, 5L))).thenReturn(List.of(audit));

        assertThat(service.audit(new MemoryRef(MemoryType.PREFERENCE, 5L))).containsExactly(audit);
        assertThat(service.audit(null)).isEmpty();
        assertThat(service.audit(new MemoryRef(MemoryType.SEMANTIC, 0L))).isEmpty();
    }

    @Test
    void softDeleteWritesDeleteAudit() {
        when(store.findById(new MemoryRef(MemoryType.SEMANTIC, 10L))).thenReturn(Optional.of(record()));
        when(store.softDeleteRecordWithAudit(eq(10L), anyLong(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(50L);
            return true;
        });

        var result = service.delete(new MemoryRef(MemoryType.SEMANTIC, 10L), new DeleteRequest("admin", "用户要求删除", false));

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        assertThat(result.getAuditId()).isEqualTo(50L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).softDeleteRecordWithAudit(eq(10L), anyLong(), captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.DELETE);
        assertThat(captor.getValue().getOldValue()).isEqualTo("增长 30%");
        assertThat(captor.getValue().getActor()).isEqualTo("admin");
        assertThat(captor.getValue().getReason()).isEqualTo("用户要求删除");
        verify(store, never()).purgeRecordWithAudit(anyLong(), any());
    }

    @Test
    void deleteRequestDefaultsActorAndReason() {
        when(store.findById(new MemoryRef(MemoryType.SEMANTIC, 10L)))
                .thenReturn(Optional.of(record()));
        when(store.softDeleteRecordWithAudit(eq(10L), anyLong(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(52L);
            return true;
        });

        var result = service.delete(new MemoryRef(MemoryType.SEMANTIC, 10L),
                new DeleteRequest(null, null, false));

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).softDeleteRecordWithAudit(eq(10L), anyLong(), captor.capture());
        assertThat(captor.getValue().getActor()).isEqualTo("admin");
        assertThat(captor.getValue().getReason()).isEqualTo("软删除");
    }

    @Test
    void purgeWritesPurgeAudit() {
        when(store.findById(new MemoryRef(MemoryType.SEMANTIC, 10L))).thenReturn(Optional.of(record()));
        when(store.purgeRecordWithAudit(eq(10L), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(51L);
            return true;
        });

        var result = service.delete(new MemoryRef(MemoryType.SEMANTIC, 10L), new DeleteRequest("admin", "物理删除", true));

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.PURGED);
        assertThat(result.getAuditId()).isEqualTo(51L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).purgeRecordWithAudit(eq(10L), captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.PURGE);
    }

    @Test
    void deleteReturnsNotFoundForMissingOrPreferenceOrDeleted() {
        assertThat(service.delete(new MemoryRef(MemoryType.SEMANTIC, 10L), new DeleteRequest("admin", "x", false)).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);
        assertThat(service.delete(new MemoryRef(MemoryType.PREFERENCE, 10L), new DeleteRequest("admin", "x", false)).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);

        var deleted = record();
        deleted.setStatus(MemoryStatus.DELETED);
        when(store.findById(new MemoryRef(MemoryType.SEMANTIC, 10L))).thenReturn(Optional.of(deleted));
        assertThat(service.delete(new MemoryRef(MemoryType.SEMANTIC, 10L), new DeleteRequest("admin", "x", false)).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);
    }

    @Test
    void deleteStoreFailureReturnsNotFoundWithReason() {
        when(store.findById(new MemoryRef(MemoryType.SEMANTIC, 10L))).thenReturn(Optional.of(record()));
        when(store.softDeleteRecordWithAudit(eq(10L), anyLong(), any()))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        var result = service.delete(new MemoryRef(MemoryType.SEMANTIC, 10L), new DeleteRequest("admin", "x", false));

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.NOT_FOUND);
        assertThat(result.getReason()).contains("存储不可用");
    }
}
