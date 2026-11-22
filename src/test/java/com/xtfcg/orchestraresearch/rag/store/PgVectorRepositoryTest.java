package com.xtfcg.orchestraresearch.rag.store;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SearchFilter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.ResultSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PgVectorRepository 向量检索单元测试（mock JdbcTemplate，不依赖真实 DB）。
 * 注意：Mockito 不执行 @PostConstruct，available 默认 false 会静默返回空，
 * 可用路径需通过反射置位（沿用 KnowledgeImportServiceTest 的既有模式）。
 */
@SuppressWarnings({"unchecked", "rawtypes"})
class PgVectorRepositoryTest {

    private JdbcTemplate jdbcTemplate;
    private PgVectorRepository repository;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        repository = new PgVectorRepository(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
    }

    @Test
    void searchSimilarReturnsEmptyWhenUnavailable() {
        // 默认 available=false（@PostConstruct 未执行）
        var hits = repository.searchSimilar(new float[]{0.1f}, 3, 0.0);

        assertThat(hits).isEmpty();
        verify(jdbcTemplate, never()).query(anyString(), (RowMapper) any(), any(Object[].class));
    }

    @Test
    void searchSimilarBuildsSqlWithMinScoreInWhereAndReturnsHits() {
        ReflectionTestUtils.setField(repository, "available", true);

        // 截获 SQL 与参数，手工执行 RowMapper 验证 VectorHit 构造。
        // 注意：Mockito 对 varargs 展开存储，getArguments() 为 [sql, rowMapper, lit, lit, minScore, lit, topK]
        when(jdbcTemplate.query(anyString(), (RowMapper) any(), any(Object[].class))).thenAnswer(inv -> {
            var args = inv.getArguments();
            var sql = (String) args[0];
            assertThat(sql)
                    .contains("SELECT source_name, file_hash, chunk_index, heading, content, "
                            + "1 - (embedding <=> ?::vector) AS score")
                    .contains("WHERE 1 - (embedding <=> ?::vector) >= ?")
                    .contains("ORDER BY embedding <=> ?::vector LIMIT ?");
            // 占位符顺序：SELECT 向量 / WHERE 向量 / WHERE minScore / ORDER 向量 / LIMIT
            assertThat(args).hasSize(7);
            assertThat(args[2]).isEqualTo("[0.100000]");
            assertThat(args[3]).isEqualTo("[0.100000]");
            assertThat(args[4]).isEqualTo(0.5);
            assertThat(args[5]).isEqualTo("[0.100000]");
            assertThat(args[6]).isEqualTo(3);

            var mapper = (RowMapper<?>) args[1];
            var rs = mock(ResultSet.class);
            when(rs.getString("source_name")).thenReturn("a.docx");
            when(rs.getString("file_hash")).thenReturn("hash-a");
            when(rs.getInt("chunk_index")).thenReturn(2);
            when(rs.getString("heading")).thenReturn("## 节");
            when(rs.getString("content")).thenReturn("内容块");
            when(rs.getDouble("score")).thenReturn(0.95);
            return List.of(mapper.mapRow(rs, 0));
        });

        var hits = repository.searchSimilar(new float[]{0.1f}, 3, 0.5);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).sourceName()).isEqualTo("a.docx");
        assertThat(hits.get(0).fileHash()).isEqualTo("hash-a");
        assertThat(hits.get(0).chunkIndex()).isEqualTo(2);
        assertThat(hits.get(0).heading()).isEqualTo("## 节");
        assertThat(hits.get(0).text()).isEqualTo("内容块");
        assertThat(hits.get(0).score()).isEqualTo(0.95);
        // 参数顺序：向量字面量、minScore、向量字面量、topK
        verify(jdbcTemplate).query(anyString(), (RowMapper) any(), any(Object[].class));
    }

    @Test
    void searchSimilarAppendsDomainAndDocTypeFilters() {
        ReflectionTestUtils.setField(repository, "available", true);
        when(jdbcTemplate.query(anyString(), (RowMapper) any(), any(Object[].class))).thenAnswer(inv -> {
            var args = inv.getArguments();
            var sql = (String) args[0];
            assertThat(sql)
                    .contains("AND domain = ?")
                    .contains("AND doc_type = ?")
                    .contains("ORDER BY embedding <=> ?::vector LIMIT ?");
            // sql, mapper, lit, lit, minScore, domain, docType, lit, topK
            assertThat(args).hasSize(9);
            assertThat(args[5]).isEqualTo("ai_industry");
            assertThat(args[6]).isEqualTo("report");
            assertThat(args[8]).isEqualTo(3);
            return List.of();
        });

        repository.searchSimilar(new float[]{0.1f}, 3, 0.35,
                new SearchFilter("ai_industry", "report"));

        verify(jdbcTemplate).query(anyString(), (RowMapper) any(), any(Object[].class));
    }

    @Test
    void insertChunksWritesMetadataColumns() {
        ReflectionTestUtils.setField(repository, "available", true);
        when(jdbcTemplate.batchUpdate(anyString(), anyList(), anyInt(), any()))
                .thenReturn(new int[][]{{1}});

        repository.insertChunks("a.docx", SourceType.BUILTIN, "hash-a",
                List.of(new PgVectorRepository.ChunkWithVector(0, "内容", new float[]{0.1f})),
                new DocMetadata("ai_industry", "report"));

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).batchUpdate(sqlCaptor.capture(), anyList(), anyInt(), any());
        assertThat(sqlCaptor.getValue()).contains("domain, doc_type");
    }

    @Test
    void updateMetadataUpdatesChunksAndImportRecord() {
        ReflectionTestUtils.setField(repository, "available", true);

        repository.updateMetadata("hash-a", new DocMetadata("ai_industry", "report"));

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).update(sqlCaptor.capture(), any(), any(), any());
        assertThat(sqlCaptor.getAllValues())
                .anyMatch(s -> s.contains("knowledge_chunks SET domain"))
                .anyMatch(s -> s.contains("knowledge_import_record SET domain"));
    }

    @Test
    void countDocsByDomainMapsRows() {
        ReflectionTestUtils.setField(repository, "available", true);
        doAnswer(inv -> {
            var handler = (RowCallbackHandler) inv.getArgument(1);
            var rs = mock(ResultSet.class);
            when(rs.getString(1)).thenReturn("ai_industry");
            when(rs.getInt(2)).thenReturn(25);
            handler.processRow(rs);
            return null;
        }).when(jdbcTemplate).query(anyString(), any(RowCallbackHandler.class));

        assertThat(repository.countDocsByDomain()).containsEntry("ai_industry", 25);
    }

    @Test
    void chunkWithVectorKeepsHeading() {
        var chunk = new PgVectorRepository.ChunkWithVector(0, "内容", "## 节", new float[]{0.1f});
        assertThat(chunk.heading()).isEqualTo("## 节");
        assertThat(new PgVectorRepository.ChunkWithVector(0, "内容", new float[]{0.1f}).heading()).isEmpty();
    }

    @Test
    void searchSimilarDegradesToEmptyOnDataAccessException() {
        ReflectionTestUtils.setField(repository, "available", true);
        when(jdbcTemplate.query(anyString(), (RowMapper) any(), any(Object[].class)))
                .thenThrow(new org.springframework.dao.DataAccessException("db down") {
                });

        var hits = repository.searchSimilar(new float[]{0.1f}, 3, 0.0);

        assertThat(hits).isEmpty();
    }
}
