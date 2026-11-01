package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class LongTermMemoryStoreLegacyMigrationTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
    }

    @Test
    void migratesOldResearchMemoryWithLegacyTaskId() {
        when(jdbcTemplate.update(anyString())).thenReturn(2);

        store.migrateLegacyResearchMemory();

        var captor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(captor.capture());
        assertThat(captor.getValue())
                .contains("INSERT INTO memory_record")
                .contains("FROM research_memory")
                .contains("'legacy:' || id")
                .contains("'EPISODIC'")
                .contains("'LEGACY'")
                .contains("NOT EXISTS");
    }

    @Test
    void missingOldTableOrFailureIsSwallowed() {
        when(jdbcTemplate.update(anyString()))
                .thenThrow(new DataAccessResourceFailureException("relation research_memory does not exist"));

        assertThatCode(store::migrateLegacyResearchMemory).doesNotThrowAnyException();
    }
}
