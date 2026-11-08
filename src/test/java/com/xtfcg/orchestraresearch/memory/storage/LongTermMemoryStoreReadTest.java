package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRef;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallQuery;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LongTermMemoryStoreReadTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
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
        when(rs.getString("evidence")).thenReturn("[]");
        when(rs.getString("artifact_refs")).thenReturn("[]");
        when(rs.getInt("version")).thenReturn(1);
        when(rs.getString("status")).thenReturn("ACTIVE");
        when(rs.getTimestamp("valid_from")).thenReturn(new Timestamp(1000L));
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(2000L));
        when(rs.getTimestamp("deleted_at")).thenReturn(null);
        when(rs.getTimestamp("expires_at")).thenReturn(null);
        return rs;
    }

    private ResultSet hitRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(10L);
        when(rs.getString("record_type")).thenReturn("SEMANTIC");
        when(rs.getString("memory_key")).thenReturn("market.size");
        when(rs.getString("hit_value")).thenReturn("2026 年销量增长 30%");
        when(rs.getDouble("score")).thenReturn(0.81);
        when(rs.getDouble("confidence")).thenReturn(0.9);
        when(rs.getString("source")).thenReturn("VERIFIED_TOOL");
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(2000L));
        when(rs.getString("evidence")).thenReturn("[]");
        return rs;
    }

    private ResultSet auditRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(20L);
        when(rs.getString("memory_type")).thenReturn("SEMANTIC");
        when(rs.getLong("memory_id")).thenReturn(10L);
        when(rs.getString("candidate_id")).thenReturn("cand-1");
        when(rs.getString("memory_key")).thenReturn("market.size");
        when(rs.getString("action")).thenReturn("UPDATE");
        when(rs.getString("old_value")).thenReturn("旧值");
        when(rs.getString("new_value")).thenReturn("新值");
        when(rs.getString("decision_factors"))
                .thenReturn("{\"sourceCredibility\":4,\"confidence\":0.9,\"observedAt\":1000,\"evidenceCount\":1}");
        when(rs.getString("reason")).thenReturn("冲突裁决");
        when(rs.getString("actor")).thenReturn("system");
        when(rs.getTimestamp("created_at")).thenReturn(new Timestamp(3000L));
        return rs;
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryBuildsFiltersAndMapsRecords() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<MemoryRecord> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(recordRow(), 0));
                });

        var query = MemoryQuery.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .keyword("增长")
                .limit(20)
                .offset(10)
                .build();

        var rows = store.query(query);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getMemoryKey()).isEqualTo("market.size");

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("record_type IN ('SEMANTIC','EPISODIC')")
                .contains("status='ACTIVE'")
                .contains("record_type=?")
                .contains("scope=?")
                .contains("owner_key=?")
                .contains("memory_key=?")
                .contains("value ILIKE ?")
                .contains("ORDER BY updated_at DESC LIMIT ? OFFSET ?");
        assertThat(argsCaptor.getValue()).containsExactly(
                "SEMANTIC", "CONVERSATION", "conv-1", "market.size",
                "%增长%", "%增长%", "%增长%", 20, 10);
    }

    @Test
    void queryReturnsEmptyForPreference() {
        assertThat(store.query(MemoryQuery.builder().type(MemoryType.PREFERENCE).build())).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryDegradesToEmptyWhenUnavailable() {
        ReflectionTestUtils.setField(store, "available", false);

        assertThat(store.query(MemoryQuery.builder().build())).isEmpty();
        verify(jdbcTemplate, org.mockito.Mockito.never())
                .query(anyString(), any(RowMapper.class), any(Object[].class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallFiltersTypesVisibilityAndMapsHits() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<RecallHit> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(hitRow(), 0));
                });
        var query = RecallQuery.builder()
                .query("新能源汽车")
                .conversationId("conv-1")
                .types(List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC))
                .topK(5)
                .minScore(0.55)
                .build();

        var hits = store.recall(new float[]{0.1f, 0.2f}, query);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(hits.get(0).getValue()).isEqualTo("2026 年销量增长 30%");
        assertThat(hits.get(0).getScore()).isEqualTo(0.81);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("COALESCE(value, summary) AS hit_value")
                .contains("record_type IN ('SEMANTIC','EPISODIC')")
                .contains("status='ACTIVE' AND embedding IS NOT NULL")
                .contains("AND (expires_at IS NULL OR expires_at > now())")
                .contains("AND (scope='GLOBAL' OR (scope='CONVERSATION' AND owner_key=?))")
                .contains("ORDER BY embedding <=> ?::vector LIMIT ?")
                .doesNotContain("record_type IN (?");
        assertThat(argsCaptor.getValue()).hasSize(6);
        assertThat(argsCaptor.getValue()[0]).isEqualTo("[0.100000,0.200000]");
        assertThat(argsCaptor.getValue()[1]).isEqualTo("[0.100000,0.200000]");
        assertThat(argsCaptor.getValue()[2]).isEqualTo(0.55);
        assertThat(argsCaptor.getValue()[3]).isEqualTo("conv-1");
        assertThat(argsCaptor.getValue()[4]).isEqualTo("[0.100000,0.200000]");
        assertThat(argsCaptor.getValue()[5]).isEqualTo(5);
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallWithoutConversationOnlyQueriesGlobal() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        var query = RecallQuery.builder()
                .query("新能源汽车")
                .types(List.of(MemoryType.SEMANTIC))
                .topK(3).minScore(0.5).build();

        store.recall(new float[]{0.1f}, query);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("record_type IN ('SEMANTIC')")
                .contains("AND (expires_at IS NULL OR expires_at > now())")
                .contains("AND scope='GLOBAL'")
                .doesNotContain("owner_key=?");
        assertThat(argsCaptor.getValue()).hasSize(5);
        assertThat(argsCaptor.getValue()[0]).isEqualTo("[0.100000]");
        assertThat(argsCaptor.getValue()[1]).isEqualTo("[0.100000]");
        assertThat(argsCaptor.getValue()[2]).isEqualTo(0.5);
        assertThat(argsCaptor.getValue()[3]).isEqualTo("[0.100000]");
        assertThat(argsCaptor.getValue()[4]).isEqualTo(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallEnablesIterativeScanAfterInitWhenSupported() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("0.8.6");
        store.initSchema();
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        store.recall(new float[]{0.1f}, RecallQuery.builder()
                .query("任务").types(List.of(MemoryType.SEMANTIC)).build());

        verify(jdbcTemplate).execute("LOAD 'vector'");
        verify(jdbcTemplate).execute("SET LOCAL hnsw.iterative_scan = strict_order");
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallSkipsIterativeScanOnOlderVectorVersion() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        when(jdbcTemplate.queryForObject(anyString(), eq(String.class))).thenReturn("0.7.4");
        store.initSchema();
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        store.recall(new float[]{0.1f}, RecallQuery.builder()
                .query("任务").types(List.of(MemoryType.SEMANTIC)).build());

        verify(jdbcTemplate, never()).execute("LOAD 'vector'");
        verify(jdbcTemplate, never()).execute("SET LOCAL hnsw.iterative_scan = strict_order");
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallReturnsEmptyWhenOnlyPreferenceRequested() {
        var query = RecallQuery.builder()
                .query("新能源汽车")
                .types(List.of(MemoryType.PREFERENCE))
                .build();

        assertThat(store.recall(new float[]{0.1f}, query)).isEmpty();
        verify(jdbcTemplate, org.mockito.Mockito.never())
                .query(anyString(), any(RowMapper.class), any(Object[].class));
    }

    @Test
    void recallThrowsWhenUnavailableOrDbFails() {
        ReflectionTestUtils.setField(store, "available", false);
        assertThatThrownBy(() -> store.recall(new float[]{0.1f}, RecallQuery.builder().build()))
                .isInstanceOf(IllegalStateException.class);

        ReflectionTestUtils.setField(store, "available", true);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThatThrownBy(() -> store.recall(new float[]{0.1f}, RecallQuery.builder().build()))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findAuditMapsDecisionFactors() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<AuditEntry> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(auditRow(), 0));
                });

        var audits = store.findAudit(new MemoryRef(MemoryType.SEMANTIC, 10L));

        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).getAuditId()).isEqualTo(20L);
        assertThat(audits.get(0).getMemoryType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(audits.get(0).getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(audits.get(0).getOldValue()).isEqualTo("旧值");
        assertThat(audits.get(0).getDecisionFactors().getEvidenceCount()).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findAuditDegradesToEmpty() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(store.findAudit(new MemoryRef(MemoryType.SEMANTIC, 10L))).isEmpty();
    }
}
