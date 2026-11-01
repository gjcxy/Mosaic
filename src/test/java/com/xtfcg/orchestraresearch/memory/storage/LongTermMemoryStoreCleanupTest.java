package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class LongTermMemoryStoreCleanupTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
    }

    @Test
    void purgeExpiredEpisodicDeletesAndWritesPurgeAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(3);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(60L);

        assertThat(store.purgeExpiredEpisodic(5000L)).isEqualTo(3);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("DELETE FROM memory_record")
                .contains("record_type='EPISODIC'")
                .contains("updated_at < ?");

        var auditSqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).queryForObject(auditSqlCaptor.capture(), eq(Long.class), argsCaptor.capture());
        assertThat(auditSqlCaptor.getValue()).contains("'AUDIT'");
        assertThat(argsCaptor.getValue()).contains("EPISODIC", "PURGE");
        assertThat(argsCaptor.getValue()[8]).isEqualTo("清理过期情景记忆 3 条");
    }

    @Test
    void purgeExpiredAuditDeletesAndWritesPurgeAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(4);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(61L);

        assertThat(store.purgeExpiredAudit(6000L)).isEqualTo(4);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("DELETE FROM memory_record")
                .contains("record_type='AUDIT'")
                .contains("created_at < ?");
    }

    @Test
    void zeroRemovedSkipsAuditAndFailurePropagates() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(0);

        assertThat(store.purgeExpiredEpisodic(1L)).isZero();
        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Long.class), any(Object[].class));

        when(jdbcTemplate.update(anyString(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThatThrownBy(() -> store.purgeExpiredAudit(1L))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    void cleanupReturnsZeroWhenUnavailable() {
        ReflectionTestUtils.setField(store, "available", false);

        assertThat(store.purgeExpiredEpisodic(1L)).isZero();
        assertThat(store.purgeExpiredAudit(1L)).isZero();
        verifyNoInteractions(jdbcTemplate);
    }
}
