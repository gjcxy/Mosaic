package com.xtfcg.orchestraresearch.memory;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 长期研究记忆仓储（pgvector 表 {@code research_memory}，JdbcTemplate 手写，与知识块同一套接入方式）。
 * <p>
 * 与 {@code knowledge_chunks} 的区别：存的是**系统自己攒下的研究结论**（任务 + 摘要 + 向量），
 * 不是外部知识文档；检索按任务语义做向量召回，规划前注入。
 * <p>
 * 可用性约定与 PgVectorRepository 一致：读方法不可用/查询失败降级返回空；
 * 写方法异常上抛，由调用方（ResearchMemoryService）决定是否吞掉（长期记忆写入不得影响主任务）。
 */
@Slf4j
@Repository
public class ResearchMemoryStore {

    private static final String TABLE_MEMORY = "research_memory";

    private final JdbcTemplate jdbcTemplate;
    private final VectorStoreConfig.EmbeddingModelConfig embeddingConfig;

    /** 记忆库是否可用：建表失败（DB 宕机等）时为 false，读操作降级返回空 */
    private volatile boolean available = false;
    private final AtomicBoolean degradedLogged = new AtomicBoolean(false);

    public ResearchMemoryStore(JdbcTemplate jdbcTemplate,
                               VectorStoreConfig.EmbeddingModelConfig embeddingConfig) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingConfig = embeddingConfig;
    }

    /**
     * 幂等初始化：建表 + 建 HNSW 索引（建索引失败仅告警，不影响功能）。
     * 向量维度复用 embedding-model.dimensions（与 knowledge_chunks 同一个嵌入式模型，维度必须一致）。
     */
    @PostConstruct
    public void initSchema() {
        var dims = embeddingConfig.getDimensions();
        try {
            jdbcTemplate.execute(StrUtil.format("""
                    CREATE TABLE IF NOT EXISTS {} (
                      id BIGSERIAL PRIMARY KEY,
                      scope VARCHAR(128),
                      task TEXT NOT NULL,
                      summary TEXT NOT NULL,
                      embedding vector({}) NOT NULL,
                      created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                    )""", TABLE_MEMORY, dims));
            try {
                jdbcTemplate.execute(StrUtil.format("""
                        CREATE INDEX IF NOT EXISTS idx_research_memory_embedding_hnsw
                        ON {} USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64)""",
                        TABLE_MEMORY));
            } catch (DataAccessException e) {
                log.warn("研究记忆 HNSW 索引创建失败（不影响功能，仅检索变慢）: {}", e.getMessage());
            }
            this.available = true;
            log.info("研究记忆表初始化成功（dimensions={}）", dims);
        } catch (DataAccessException e) {
            this.available = false;
            log.warn("研究记忆表初始化失败，长期记忆降级不可用（应用照常运行）: {}", e.getMessage());
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    /**
     * 写入一条研究记忆。
     *
     * @param scope   会话范围（conversationId，可为空）
     * @param task    任务文本
     * @param summary 结论摘要（已截断）
     * @param vector  任务+摘要的嵌入向量
     */
    public void insertMemory(String scope, String task, String summary, float[] vector) {
        var sql = StrUtil.format("""
                INSERT INTO {} (scope, task, summary, embedding)
                VALUES (?, ?, ?, ?::vector)""", TABLE_MEMORY);
        jdbcTemplate.update(sql, StrUtil.truncateUtf8(scope, 128), task, summary,
                VectorLiterals.toVectorLiteral(vector));
    }

    /**
     * 语义检索最相似的研究记忆。
     *
     * @param queryEmbedding 查询向量
     * @param scope          限定范围（为空则全库检索）
     * @param topK           返回条数上限
     * @param minScore       最低余弦相似度（SQL 侧过滤，避免后置过滤破坏候选集）
     * @return 命中记忆（按相似度降序）；库不可用或查询失败时返回空列表
     */
    public List<MemoryHit> searchSimilar(float[] queryEmbedding, String scope, int topK, double minScore) {
        if (!isAvailable()) {
            degradeOnce("searchSimilar");
            return List.of();
        }
        var vectorLiteral = VectorLiterals.toVectorLiteral(queryEmbedding);
        var hasScope = StrUtil.isNotBlank(scope);
        // 占位符顺序：SELECT 向量 / scope（可选）/ minScore / ORDER 向量 / LIMIT
        var sql = StrUtil.format("""
                SELECT task, summary, 1 - (embedding <=> ?::vector) AS score
                FROM {} WHERE 1 - (embedding <=> ?::vector) >= ?{}
                ORDER BY embedding <=> ?::vector LIMIT ?""",
                TABLE_MEMORY, hasScope ? " AND scope = ?" : "");
        // 显式 (Object[]) 转型：选中带参数的 3 参重载（避免把数组当作参数列表展开）
        var args = hasScope
                ? new Object[]{vectorLiteral, minScore, scope, vectorLiteral, topK}
                : new Object[]{vectorLiteral, minScore, vectorLiteral, topK};
        try {
            return jdbcTemplate.query(sql, (rs, rowNum) -> new MemoryHit(
                            rs.getString("task"),
                            rs.getString("summary"),
                            rs.getDouble("score")),
                    (Object[]) args);
        } catch (DataAccessException e) {
            log.warn("研究记忆检索失败（降级返回空结果）: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 研究记忆条数（按 scope 过滤，供测试与调试端点使用）。
     */
    public int countByScope(String scope) {
        if (!isAvailable()) {
            degradeOnce("countByScope");
            return 0;
        }
        try {
            var sql = StrUtil.isBlank(scope)
                    ? StrUtil.format("SELECT COUNT(*) FROM {}", TABLE_MEMORY)
                    : StrUtil.format("SELECT COUNT(*) FROM {} WHERE scope = ?", TABLE_MEMORY);
            var count = StrUtil.isBlank(scope)
                    ? jdbcTemplate.queryForObject(sql, Integer.class)
                    : jdbcTemplate.queryForObject(sql, Integer.class, scope);
            return count == null ? 0 : count;
        } catch (DataAccessException e) {
            log.warn("研究记忆计数失败（返回 0）: {}", e.getMessage());
            return 0;
        }
    }

    private void degradeOnce(String op) {
        if (degradedLogged.compareAndSet(false, true)) {
            log.warn("研究记忆库不可用，读操作（{}）降级返回空结果", op);
        }
    }

    /**
     * 研究记忆命中：任务 + 摘要 + 相似度
     */
    public record MemoryHit(String task, String summary, double score) {
    }
}
