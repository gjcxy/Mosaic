package com.xtfcg.orchestraresearch.memory;

import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.ResultSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ResearchMemoryStore 单元测试（纯单元测试，mock JdbcTemplate，不连库）：
 * SQL 纪律（scope 过滤、参数顺序、向量字面量格式）与降级行为（不可用返回空、查询异常返回空、写异常上抛）。
 */
class ResearchMemoryStoreTest {

    private JdbcTemplate jdbcTemplate;
    private ResearchMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new ResearchMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        // 绕过 @PostConstruct 建表（需要真实 DB），直接标记可用
        ReflectionTestUtils.setField(store, "available", true);
    }

    private ResultSet resultSet(String task, String summary, double score) throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getString("task")).thenReturn(task);
        when(rs.getString("summary")).thenReturn(summary);
        when(rs.getDouble("score")).thenReturn(score);
        return rs;
    }

    @Test
    void insertMemoryBindsScopeTaskSummaryAndVectorLiteral() {
        store.insertMemory("conv-1", "任务文本", "摘要文本", new float[]{0.1f, 0.2f, 0.3f});

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var scopeCaptor = ArgumentCaptor.forClass(String.class);
        var taskCaptor = ArgumentCaptor.forClass(String.class);
        var summaryCaptor = ArgumentCaptor.forClass(String.class);
        var vectorCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), scopeCaptor.capture(), taskCaptor.capture(),
                summaryCaptor.capture(), vectorCaptor.capture());

        assertThat(sqlCaptor.getValue()).contains("INSERT INTO research_memory").contains("?::vector");
        assertThat(scopeCaptor.getValue()).isEqualTo("conv-1");
        assertThat(taskCaptor.getValue()).isEqualTo("任务文本");
        assertThat(summaryCaptor.getValue()).isEqualTo("摘要文本");
        // 向量字面量必须 6 位小数、逗号分隔（VectorLiterals 的公共契约）
        assertThat(vectorCaptor.getValue()).isEqualTo("[0.100000,0.200000,0.300000]");
    }

    @Test
    void insertMemoryThrowsWhenDatabaseFails() {
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> store.insertMemory("conv-1", "任务", "摘要", new float[]{0.1f}))
                .isInstanceOf(DataAccessException.class);
        // 写路径刻意不降级、异常上抛：由上层（ResearchMemoryService）决定如何处置
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchSimilarMapsRowsToHits() {
        when(jdbcTemplate.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class))).thenAnswer(invocation -> {
            org.springframework.jdbc.core.RowMapper<ResearchMemoryStore.MemoryHit> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(resultSet("任务A", "摘要A", 0.81), 0));
        });

        var hits = store.searchSimilar(new float[]{0.1f}, "conv-1", 3, 0.55);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).task()).isEqualTo("任务A");
        assertThat(hits.get(0).summary()).isEqualTo("摘要A");
        assertThat(hits.get(0).score()).isEqualTo(0.81);
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchSimilarSqlFiltersByScopeAndMinScore() {
        when(jdbcTemplate.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class))).thenReturn(List.of());

        store.searchSimilar(new float[]{0.1f}, "conv-1", 3, 0.55);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(org.springframework.jdbc.core.RowMapper.class),
                argsCaptor.capture());

        var sql = sqlCaptor.getValue();
        assertThat(sql).contains("FROM research_memory")
                .contains("1 - (embedding <=> ?::vector) >= ?")
                .contains("AND scope = ?")
                .contains("ORDER BY embedding <=> ?::vector")
                .contains("LIMIT ?");
        // 占位符顺序：SELECT 向量 / minScore / scope / ORDER 向量 / topK
        assertThat(argsCaptor.getValue()).hasSize(5);
        assertThat(argsCaptor.getValue()[1]).isEqualTo(0.55);
        assertThat(argsCaptor.getValue()[2]).isEqualTo("conv-1");
        assertThat(argsCaptor.getValue()[4]).isEqualTo(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchSimilarWithoutScopeOmitsScopeFilter() {
        when(jdbcTemplate.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class))).thenReturn(List.of());

        store.searchSimilar(new float[]{0.1f}, null, 3, 0.55);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(org.springframework.jdbc.core.RowMapper.class),
                argsCaptor.capture());

        assertThat(sqlCaptor.getValue()).doesNotContain("scope = ?");
        // 占位符顺序：SELECT 向量 / minScore / ORDER 向量 / topK
        assertThat(argsCaptor.getValue()).hasSize(4);
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchSimilarDegradesToEmptyOnQueryFailure() {
        when(jdbcTemplate.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class))).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        assertThat(store.searchSimilar(new float[]{0.1f}, null, 3, 0.0)).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchSimilarReturnsEmptyWhenUnavailable() {
        ReflectionTestUtils.setField(store, "available", false);

        assertThat(store.searchSimilar(new float[]{0.1f}, null, 3, 0.0)).isEmpty();
    }
}
