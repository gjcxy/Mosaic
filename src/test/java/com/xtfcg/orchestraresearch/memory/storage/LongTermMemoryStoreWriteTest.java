package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryKey;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class LongTermMemoryStoreWriteTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
    }

    private static MemoryRecord record() {
        return MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .taskId("task-1")
                .conversationId("conv-1")
                .goal("调研新能源汽车")
                .value("2026 年销量增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.TOOL_RESULT).ref("s1").observedAt(1L).build()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(1000L)
                .updatedAt(2000L)
                .build();
    }

    private static AuditEntry audit(AuditAction action) {
        return AuditEntry.builder()
                .memoryType(MemoryType.SEMANTIC)
                .memoryId(10L)
                .candidateId("cand-1")
                .memoryKey("market.size")
                .action(action)
                .oldValue("旧值")
                .newValue("新值")
                .decisionFactors(AuditEntry.DecisionFactors.builder()
                        .sourceCredibility(4).confidence(0.9).observedAt(1000L).evidenceCount(1).build())
                .reason("测试")
                .actor("system")
                .createdAt(3000L)
                .build();
    }

    private ResultSet recordRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(10L);
        when(rs.getString("record_type")).thenReturn("SEMANTIC");
        when(rs.getString("scope")).thenReturn("CONVERSATION");
        when(rs.getString("owner_key")).thenReturn("conv-1");
        when(rs.getString("memory_key")).thenReturn("market.size");
        when(rs.getString("task_id")).thenReturn("task-1");
        when(rs.getString("conversation_id")).thenReturn("conv-1");
        when(rs.getString("goal")).thenReturn("调研新能源汽车");
        when(rs.getString("value")).thenReturn("2026 年销量增长 30%");
        when(rs.getString("summary")).thenReturn("增长 30%");
        when(rs.getString("outcome")).thenReturn("SUCCEEDED");
        when(rs.getDouble("confidence")).thenReturn(0.9);
        when(rs.getString("source")).thenReturn("VERIFIED_TOOL");
        when(rs.getString("evidence")).thenReturn("[{\"kind\":\"TOOL_RESULT\",\"ref\":\"s1\",\"observedAt\":1}]");
        when(rs.getString("artifact_refs")).thenReturn("[]");
        when(rs.getInt("version")).thenReturn(1);
        when(rs.getString("status")).thenReturn("ACTIVE");
        when(rs.getTimestamp("valid_from")).thenReturn(new Timestamp(1000L));
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(2000L));
        when(rs.getTimestamp("deleted_at")).thenReturn(null);
        when(rs.getTimestamp("expires_at")).thenReturn(null);
        return rs;
    }

    @Test
    void initSchemaMarksAvailableWhenMemoryTableExists() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("0.8.6");

        store.initSchema();

        assertThat(store.isAvailable()).isTrue();
        verify(jdbcTemplate, never()).execute(anyString());
    }

    @Test
    void initSchemaMarksUnavailableWhenMemoryTableMissing() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);

        store.initSchema();

        assertThat(store.isAvailable()).isFalse();
        verify(jdbcTemplate, never()).execute(anyString());
        verify(jdbcTemplate, never()).update(anyString());
    }

    @Test
    void insertRecordWithAuditReturnsIdAndWritesAudit() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(10L, 20L);

        var audit = audit(AuditAction.INSERT);
        var inserted = store.insertRecordWithAudit(record(), new float[]{0.1f, 0.2f}, audit);

        assertThat(inserted.getId()).isEqualTo(10L);
        assertThat(audit.getMemoryId()).isEqualTo(10L);
        assertThat(audit.getAuditId()).isEqualTo(20L);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate, times(2)).queryForObject(sqlCaptor.capture(), eq(Long.class), argsCaptor.capture());
        assertThat(sqlCaptor.getAllValues().get(0)).contains("INSERT INTO memory_record")
                .contains("?::jsonb").contains("?::vector").contains("RETURNING id");
        assertThat(sqlCaptor.getAllValues().get(1)).contains("'AUDIT'")
                .contains("'AUDIT', ?").contains("RETURNING id");
        assertThat(argsCaptor.getAllValues().get(0)).contains("[0.100000,0.200000]");
    }

    @Test
    void updateRecordWithAuditWritesAuditWhenRowUpdated() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(21L);

        var audit = audit(AuditAction.UPDATE);
        assertThat(store.updateRecordWithAudit(record(), new float[]{0.3f}, audit)).isTrue();

        assertThat(audit.getMemoryId()).isEqualTo(10L);
        assertThat(audit.getAuditId()).isEqualTo(21L);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("UPDATE memory_record SET")
                .contains("version=?").contains("embedding=?::vector")
                .contains("status='ACTIVE'");
    }

    @Test
    void updateRecordWithAuditReturnsFalseWhenNoRow() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(0);

        assertThat(store.updateRecordWithAudit(record(), new float[]{0.3f}, audit(AuditAction.UPDATE))).isFalse();
        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Long.class), any(Object[].class));
    }

    @Test
    void softDeleteAndPurgeWriteAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(31L, 32L);

        var soft = audit(AuditAction.DELETE);
        var purge = audit(AuditAction.PURGE);
        assertThat(store.softDeleteRecordWithAudit(10L, 4000L, soft)).isTrue();
        assertThat(store.purgeRecordWithAudit(10L, purge)).isTrue();

        assertThat(soft.getAuditId()).isEqualTo(31L);
        assertThat(purge.getAuditId()).isEqualTo(32L);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getAllValues().get(0)).contains("SET status='DELETED'")
                .contains("deleted_at=?");
        assertThat(sqlCaptor.getAllValues().get(1)).contains("DELETE FROM memory_record");
    }

    @Test
    @SuppressWarnings("unchecked")
    void findActiveSemanticMapsRecord() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<MemoryRecord> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(recordRow(), 0));
                });

        var found = store.findActiveSemantic(new MemoryKey(MemoryScope.CONVERSATION, "conv-1", "market.size"));

        assertThat(found).isPresent();
        assertThat(found.get().getId()).isEqualTo(10L);
        assertThat(found.get().getRecordType()).isEqualTo(MemoryRecordType.SEMANTIC);
        assertThat(found.get().getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
        assertThat(found.get().getEvidence()).hasSize(1);
        assertThat(found.get().getValidFrom()).isEqualTo(1000L);
        assertThat(found.get().getUpdatedAt()).isEqualTo(2000L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findEpisodicByTaskIdAndFindById() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<MemoryRecord> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(recordRow(), 0));
                });

        assertThat(store.findEpisodicByTaskId("task-1")).isPresent();
        assertThat(store.findById(new MemoryRef(MemoryType.SEMANTIC, 10L))).isPresent();
        assertThat(store.findById(new MemoryRef(MemoryType.PREFERENCE, 10L))).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void readFailureDegradesToEmpty() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(store.findActiveSemantic(new MemoryKey(MemoryScope.CONVERSATION, "conv-1", "k"))).isEmpty();
        assertThat(store.findEpisodicByTaskId("task-1")).isEmpty();
        assertThat(store.findById(new MemoryRef(MemoryType.SEMANTIC, 1L))).isEmpty();
    }

    @Test
    void writeFailurePropagates() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThatThrownBy(() -> store.insertRecordWithAudit(record(), new float[]{0.1f}, audit(AuditAction.INSERT)))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }
}
