package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceKey;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceOwners;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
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

class PreferenceStoreTest {

    private JdbcTemplate jdbcTemplate;
    private PreferenceStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new PreferenceStore(jdbcTemplate);
        ReflectionTestUtils.setField(store, "available", true);
    }

    private static UserPreference preference() {
        return UserPreference.builder()
                .id(20L)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("user-1")
                .prefKey("report.language")
                .prefValue("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(100L)
                .updatedAt(200L)
                .build();
    }

    private static AuditEntry audit(AuditAction action) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(20L)
                .candidateId("cand-1")
                .memoryKey("report.language")
                .action(action)
                .oldValue("英文")
                .newValue("中文")
                .reason("测试")
                .actor("system")
                .createdAt(300L)
                .build();
    }

    private ResultSet preferenceRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(20L);
        when(rs.getString("scope")).thenReturn("GLOBAL");
        when(rs.getString("owner_key")).thenReturn("user-1");
        when(rs.getString("pref_key")).thenReturn("report.language");
        when(rs.getString("pref_value")).thenReturn("中文");
        when(rs.getDouble("confidence")).thenReturn(0.95);
        when(rs.getString("source")).thenReturn("USER_EXPLICIT");
        when(rs.getString("evidence")).thenReturn("[]");
        when(rs.getInt("version")).thenReturn(1);
        when(rs.getString("status")).thenReturn("ACTIVE");
        when(rs.getTimestamp("valid_from")).thenReturn(new Timestamp(100L));
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(200L));
        when(rs.getTimestamp("deleted_at")).thenReturn(null);
        return rs;
    }

    @Test
    void initSchemaMarksAvailableWhenRequiredTablesExist() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);

        store.initSchema();

        assertThat(store.isAvailable()).isTrue();
        verify(jdbcTemplate, never()).execute(anyString());
    }

    @Test
    void initSchemaMarksUnavailableWhenRequiredTablesMissing() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);

        store.initSchema();

        assertThat(store.isAvailable()).isFalse();
        verify(jdbcTemplate, never()).execute(anyString());
    }

    @Test
    void insertAndUpdateWriteAuditInStore() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(20L, 30L);
        var insertAudit = audit(AuditAction.INSERT);
        var inserted = store.insertWithAudit(preference(), insertAudit);

        assertThat(inserted.getId()).isEqualTo(20L);
        assertThat(insertAudit.getAuditId()).isEqualTo(30L);

        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(31L);
        var updateAudit = audit(AuditAction.UPDATE);
        assertThat(store.updateWithAudit(preference(), updateAudit)).isTrue();
        assertThat(updateAudit.getAuditId()).isEqualTo(31L);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(3)).queryForObject(sqlCaptor.capture(), eq(Long.class), any(Object[].class));
        assertThat(sqlCaptor.getAllValues().get(0)).contains("INSERT INTO user_preference")
                .contains("RETURNING id");
        assertThat(sqlCaptor.getAllValues().get(1)).contains("'AUDIT'");
        assertThat(sqlCaptor.getAllValues().get(2)).contains("'AUDIT'");
    }

    @Test
    void softDeleteAndPurgeWriteAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(40L, 41L);

        var soft = audit(AuditAction.DELETE);
        var purge = audit(AuditAction.PURGE);
        assertThat(store.softDeleteWithAudit(20L, 500L, soft)).isTrue();
        assertThat(store.purgeWithAudit(20L, purge)).isTrue();
        assertThat(soft.getAuditId()).isEqualTo(40L);
        assertThat(purge.getAuditId()).isEqualTo(41L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findActiveAndFindByIdMapRows() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<UserPreference> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(preferenceRow(), 0));
                });

        assertThat(store.findActive(new PreferenceKey(MemoryScope.GLOBAL, "user-1", "report.language"))).isPresent();
        assertThat(store.findById(20L)).isPresent();
    }

    @Test
    @SuppressWarnings("unchecked")
    void loadActiveQueriesConversationAndGlobalOwners() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<UserPreference> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(preferenceRow(), 0));
                });

        var loaded = store.loadActive(new PreferenceOwners("conv-1", "user-1"));

        assertThat(loaded).hasSize(1);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("(scope='CONVERSATION' AND owner_key=?)")
                .contains("(scope='GLOBAL' AND owner_key=?)")
                .contains("ORDER BY pref_key ASC, updated_at DESC");
        assertThat(argsCaptor.getValue()).containsExactly("conv-1", "user-1");
    }

    @Test
    void loadActiveWithBlankOwnerOmitsThatBranch() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        store.loadActive(new PreferenceOwners("conv-1", " "));

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("scope='CONVERSATION'")
                .doesNotContain("scope='GLOBAL'");
    }

    @Test
    @SuppressWarnings("unchecked")
    void readFailureDegradesAndWriteFailurePropagates() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThat(store.findActive(new PreferenceKey(MemoryScope.GLOBAL, "user-1", "k"))).isEmpty();
        assertThat(store.findById(1L)).isEmpty();
        assertThat(store.loadActive(new PreferenceOwners("conv-1", "user-1"))).isEmpty();

        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThatThrownBy(() -> store.insertWithAudit(preference(), audit(AuditAction.INSERT)))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryActiveFiltersByOwnerAndOptionalScope() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<UserPreference> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(preferenceRow(), 0));
                });

        var loaded = store.queryActive(new PreferenceQuery(MemoryScope.GLOBAL, "user-1"));

        assertThat(loaded).hasSize(1);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("WHERE status='ACTIVE' AND owner_key=?")
                .contains("AND scope=?")
                .contains("ORDER BY scope ASC, pref_key ASC");
        assertThat(argsCaptor.getValue()).containsExactly("user-1", "GLOBAL");
    }

    @Test
    void queryActiveWithBlankOwnerReturnsEmpty() {
        assertThat(store.queryActive(new PreferenceQuery(MemoryScope.GLOBAL, " "))).isEmpty();
        verifyNoInteractions(jdbcTemplate);
    }
}
