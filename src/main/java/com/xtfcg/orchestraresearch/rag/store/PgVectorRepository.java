package com.xtfcg.orchestraresearch.rag.store;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.memory.VectorLiterals;

import cn.hutool.core.util.StrUtil;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * pgvector 知识库仓储（手写 JdbcTemplate 实现，不依赖 Spring AI 高层抽象）
 * <p>
 * 两张表：
 * <ul>
 *   <li>{@code knowledge_chunks}：向量块，source_type 区分 builtin/upload，file_hash 记录来源指纹</li>
 *   <li>{@code knowledge_import_record}：导入记录，file_hash 唯一约束是文件指纹去重的落库核心，
 *       status 区分 PENDING/SUCCESS/FAILED，重启后非 SUCCESS 记录可安全重导</li>
 * </ul>
 * 初始化（建扩展/建表/建索引）在 @PostConstruct 中幂等执行，失败仅降级为不可用（available=false），
 * 应用照常启动；读方法在不可用时返回空结果，写方法异常向上抛（由导入编排标记任务 FAILED）。
 */
@Slf4j
@Repository
public class PgVectorRepository {

    private static final String TABLE_CHUNKS = "knowledge_chunks";
    private static final String TABLE_IMPORT_RECORD = "knowledge_import_record";
    // 长期研究记忆表：存系统自己攒的研究结论（任务+摘要+向量），与知识块同库不同表，
    // 建在同一个 initSchema 里保证两表的向量维度（embedding-model.dimensions）永远一致
    private static final String TABLE_RESEARCH_MEMORY = "research_memory";

    private final JdbcTemplate jdbcTemplate;
    private final VectorStoreConfig.EmbeddingModelConfig embeddingConfig;

    /** 向量库是否可用：初始化失败（DB 宕机/权限不足等）时为 false，全部读操作降级返回空 */
    private volatile boolean available = false;
    private final AtomicBoolean degradedLogged = new AtomicBoolean(false);

    public PgVectorRepository(JdbcTemplate jdbcTemplate,
                              VectorStoreConfig.EmbeddingModelConfig embeddingConfig) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingConfig = embeddingConfig;
    }

    /**
     * 幂等初始化：建扩展、建表、建 HNSW 索引（索引失败仅告警，不影响正确性）。
     * 向量维度由 embedding-model.dimensions 注入 DDL，保证列定义永远跟配置一致。
     */
    @PostConstruct
    public void initSchema() {
        var dims = embeddingConfig.getDimensions();
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute(StrUtil.format("""
                    CREATE TABLE IF NOT EXISTS {} (
                      id BIGSERIAL PRIMARY KEY,
                      source_name VARCHAR(255) NOT NULL,
                      source_type VARCHAR(16) NOT NULL,
                      file_hash CHAR(64) NOT NULL,
                      chunk_index INT NOT NULL,
                      content TEXT NOT NULL,
                      embedding vector({}) NOT NULL,
                      created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                    )""", TABLE_CHUNKS, dims));
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS heading VARCHAR(512)""", TABLE_CHUNKS));
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS domain VARCHAR(64) NOT NULL DEFAULT 'general'""",
                    TABLE_CHUNKS));
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'other'""",
                    TABLE_CHUNKS));
            jdbcTemplate.execute(StrUtil.format("""
                    CREATE TABLE IF NOT EXISTS {} (
                      id BIGSERIAL PRIMARY KEY,
                      file_name VARCHAR(255) NOT NULL,
                      file_hash CHAR(64) NOT NULL UNIQUE,
                      source_type VARCHAR(16) NOT NULL,
                      status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                      chunk_count INT NOT NULL DEFAULT 0,
                      error_msg TEXT,
                      created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                      updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                    )""", TABLE_IMPORT_RECORD));
            // 上传文档落盘路径（重启重导数据源）；旧库无此列，幂等补列
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS file_path VARCHAR(512)""",
                    TABLE_IMPORT_RECORD));
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS domain VARCHAR(64) NOT NULL DEFAULT 'general'""",
                    TABLE_IMPORT_RECORD));
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'other'""",
                    TABLE_IMPORT_RECORD));
            // 旧长期研究记忆表：只读保留，供 memory_record 一次性迁移；新写入走 memory_record
            jdbcTemplate.execute(StrUtil.format("""
                    CREATE TABLE IF NOT EXISTS {} (
                      id BIGSERIAL PRIMARY KEY,
                      scope VARCHAR(128),
                      task TEXT NOT NULL,
                      summary TEXT NOT NULL,
                      embedding vector({}) NOT NULL,
                      created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                    )""", TABLE_RESEARCH_MEMORY, dims));
            try {
                jdbcTemplate.execute(StrUtil.format("""
                        CREATE INDEX IF NOT EXISTS idx_chunks_embedding_hnsw
                        ON {} USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64)""",
                        TABLE_CHUNKS));
                jdbcTemplate.execute(StrUtil.format("""
                        CREATE INDEX IF NOT EXISTS idx_research_memory_embedding_hnsw
                        ON {} USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64)""",
                        TABLE_RESEARCH_MEMORY));
            } catch (DataAccessException e) {
                log.warn("HNSW 索引创建失败（不影响功能，仅检索变慢）: {}", e.getMessage());
            }
            this.available = true;
            log.info("pgvector 知识库初始化成功（dimensions={}）", dims);
        } catch (DataAccessException e) {
            this.available = false;
            log.warn("pgvector 知识库初始化失败，知识导入功能降级不可用（应用照常运行）: {}", e.getMessage());
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    /**
     * 批量插入向量块。
     *
     * @return 实际插入行数
     */
    public int insertChunks(String sourceName, SourceType sourceType, String fileHash, List<ChunkWithVector> chunks) {
        return insertChunks(sourceName, sourceType, fileHash, chunks, DocMetadata.BUILTIN_FALLBACK);
    }

    public int insertChunks(String sourceName, SourceType sourceType, String fileHash,
                            List<ChunkWithVector> chunks, DocMetadata metadata) {
        var sql = StrUtil.format("""
                INSERT INTO {} (source_name, source_type, file_hash, chunk_index, heading, content,
                                domain, doc_type, embedding)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::vector)""", TABLE_CHUNKS);
        var name = StrUtil.truncateUtf8(sourceName, 255);
        var type = sourceType.name().toLowerCase(Locale.ROOT);
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        var rows = jdbcTemplate.batchUpdate(sql, chunks, 50, (ps, c) -> {
            ps.setString(1, name);
            ps.setString(2, type);
            ps.setString(3, fileHash);
            ps.setInt(4, c.index());
            ps.setString(5, StrUtil.truncateUtf8(c.heading(), 512));
            ps.setString(6, c.text());
            ps.setString(7, meta.domain());
            ps.setString(8, meta.docType());
            ps.setString(9, toVectorLiteral(c.vector()));
        });
        // 带 batchSize 的重载返回 int[][]（外层为批次，内层为语句），累加得到总行数
        var count = 0;
        for (int[] batch : rows) {
            for (int row : batch) {
                count += row;
            }
        }
        return count;
    }

    /**
     * 语义去重检索：查询与 query 向量最相似的「其他文件」块（排除同文件，避免重叠分块自误伤）。
     *
     * @param query       查询向量
     * @param excludeHash 排除的文件指纹（当前正在导入的文件）
     * @return 最高余弦相似度（1 - 余弦距离），库为空或无其他文件时返回 -1.0
     */
    public double maxSimilarity(float[] query, String excludeHash) {
        if (!isAvailable()) {
            degradeOnce("maxSimilarity");
            return -1.0;
        }
        var sql = StrUtil.format("""
                SELECT 1 - (embedding <=> ?::vector) AS score
                FROM {} WHERE file_hash <> ?
                ORDER BY embedding <=> ?::vector LIMIT 1""", TABLE_CHUNKS);
        try {
            var lit = toVectorLiteral(query);
            var scores = jdbcTemplate.query(sql, (rs, i) -> rs.getDouble(1), lit, excludeHash, lit);
            return scores.isEmpty() ? -1.0 : scores.get(0);
        } catch (DataAccessException e) {
            log.warn("语义去重检索失败（降级为不去重继续导入）: {}", e.getMessage());
            return -1.0;
        }
    }

    /**
     * 向量检索：按余弦相似度返回最相似的 topK 块（混合检索的向量通道）。
     *
     * @param query    查询向量
     * @param topK     返回条数上限
     * @param minScore 最低相似度阈值（SQL 侧过滤，避免后置过滤破坏候选集）
     * @return 命中块（含来源文件名、内容与相似度），库不可用时返回空列表
     */
    public List<VectorHit> searchSimilar(float[] query, int topK, double minScore) {
        return searchSimilar(query, topK, minScore, SearchFilter.none());
    }

    public List<VectorHit> searchSimilar(float[] query, int topK, double minScore, SearchFilter filter) {
        if (!isAvailable()) {
            degradeOnce("searchSimilar");
            return List.of();
        }
        var safeFilter = filter == null ? SearchFilter.none() : filter;
        var sql = new StringBuilder("""
                SELECT source_name, file_hash, chunk_index, heading, content, 1 - (embedding <=> ?::vector) AS score
                FROM %s WHERE 1 - (embedding <=> ?::vector) >= ?
                """.formatted(TABLE_CHUNKS));
        var lit = toVectorLiteral(query);
        var args = new ArrayList<Object>();
        args.add(lit);
        args.add(lit);
        args.add(minScore);
        if (safeFilter.hasDomain()) {
            sql.append(" AND domain = ?");
            args.add(safeFilter.domain());
        }
        if (safeFilter.hasDocType()) {
            sql.append(" AND doc_type = ?");
            args.add(safeFilter.docType());
        }
        sql.append(" ORDER BY embedding <=> ?::vector LIMIT ?");
        args.add(lit);
        args.add(topK);
        try {
            return jdbcTemplate.query(sql.toString(), (rs, i) -> new VectorHit(
                    rs.getString("source_name"), rs.getString("file_hash"),
                    rs.getInt("chunk_index"), rs.getString("heading"),
                    rs.getString("content"), rs.getDouble("score")), args.toArray());
        } catch (DataAccessException e) {
            log.warn("向量检索失败（降级返回空结果）: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 只更新标签，不重导内容（启动回填）。
     */
    public void updateMetadata(String fileHash, DocMetadata metadata) {
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        jdbcTemplate.update(StrUtil.format(
                        "UPDATE {} SET domain = ?, doc_type = ? WHERE file_hash = ?", TABLE_CHUNKS),
                meta.domain(), meta.docType(), fileHash);
        jdbcTemplate.update(StrUtil.format(
                        "UPDATE {} SET domain = ?, doc_type = ? WHERE file_hash = ?", TABLE_IMPORT_RECORD),
                meta.domain(), meta.docType(), fileHash);
    }

    /**
     * 各 domain 的文档数（按 file_hash 去重），启动摘要用。
     */
    public Map<String, Integer> countDocsByDomain() {
        if (!isAvailable()) {
            return Map.of();
        }
        var sql = StrUtil.format(
                "SELECT domain, count(DISTINCT file_hash) FROM {} GROUP BY domain", TABLE_CHUNKS);
        var result = new LinkedHashMap<String, Integer>();
        try {
            jdbcTemplate.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                    result.put(rs.getString(1), rs.getInt(2)));
            return result;
        } catch (DataAccessException e) {
            log.warn("知识库域分布统计失败: {}", e.getMessage());
            return Map.of();
        }
    }

    /**
     * 删除某文件指纹的全部向量块（重导前清理，保证幂等）。
     */
    public int deleteByHash(String fileHash) {
        var sql = StrUtil.format("DELETE FROM {} WHERE file_hash = ?", TABLE_CHUNKS);
        return jdbcTemplate.update(sql, fileHash);
    }

    /**
     * 按文件指纹查导入记录。
     *
     * @return 记录，不存在时返回 null
     */
    public ImportRecord findByHash(String fileHash) {
        if (!isAvailable()) {
            degradeOnce("findByHash");
            return null;
        }
        var sql = StrUtil.format("""
                SELECT file_name, file_hash, source_type, status, chunk_count, error_msg, file_path,
                       domain, doc_type
                FROM {} WHERE file_hash = ?""", TABLE_IMPORT_RECORD);
        try {
            var list = jdbcTemplate.query(sql, (rs, i) -> new ImportRecord(
                    rs.getString("file_name"),
                    rs.getString("file_hash"),
                    rs.getString("source_type"),
                    rs.getString("status"),
                    rs.getInt("chunk_count"),
                    rs.getString("error_msg"),
                    rs.getString("file_path"),
                    rs.getString("domain"),
                    rs.getString("doc_type")), fileHash);
            return list.isEmpty() ? null : list.get(0);
        } catch (DataAccessException e) {
            log.warn("导入记录查询失败（降级为不存在，允许重新导入）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 导入记录分页查询（管理端点与启动重导扫描用）。
     * status 为空查全部，按 updated_at 倒序；记录在库中为小写状态（与 upsert 一致）。
     *
     * @param status 状态过滤（SUCCESS/PENDING/FAILED，大小写不敏感），null 查全部
     */
    public List<ImportRecord> listImportRecords(String status, int limit, int offset) {
        if (!isAvailable()) {
            degradeOnce("listImportRecords");
            return List.of();
        }
        var select = """
                SELECT file_name, file_hash, source_type, status, chunk_count, error_msg, file_path,
                       domain, doc_type
                FROM {}""";
        var sql = status == null || status.isBlank()
                ? StrUtil.format(select + " ORDER BY updated_at DESC LIMIT ? OFFSET ?", TABLE_IMPORT_RECORD)
                : StrUtil.format(select + " WHERE status = ? ORDER BY updated_at DESC LIMIT ? OFFSET ?", TABLE_IMPORT_RECORD);
        try {
            var mapper = (org.springframework.jdbc.core.RowMapper<ImportRecord>) (rs, i) -> new ImportRecord(
                    rs.getString("file_name"),
                    rs.getString("file_hash"),
                    rs.getString("source_type"),
                    rs.getString("status"),
                    rs.getInt("chunk_count"),
                    rs.getString("error_msg"),
                    rs.getString("file_path"),
                    rs.getString("domain"),
                    rs.getString("doc_type"));
            return status == null || status.isBlank()
                    ? jdbcTemplate.query(sql, mapper, limit, offset)
                    : jdbcTemplate.query(sql, mapper, status.toUpperCase(Locale.ROOT), limit, offset);
        } catch (DataAccessException e) {
            log.warn("导入记录列表查询失败（返回空）: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 写入/更新导入记录（PENDING 占位与最终状态共用）。
     * file_hash 唯一约束保证并发场景下同一文件只有一条记录。
     */
    public void upsertImportRecord(String fileName, String fileHash, SourceType sourceType, String status,
                                   int chunkCount, String errorMsg, String filePath) {
        upsertImportRecord(fileName, fileHash, sourceType, status, chunkCount, errorMsg, filePath,
                DocMetadata.BUILTIN_FALLBACK);
    }

    public void upsertImportRecord(String fileName, String fileHash, SourceType sourceType, String status,
                                   int chunkCount, String errorMsg, String filePath, DocMetadata metadata) {
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        var sql = StrUtil.format("""
                INSERT INTO {} (file_name, file_hash, source_type, status, chunk_count, error_msg,
                                file_path, domain, doc_type)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (file_hash) DO UPDATE SET
                  file_name = EXCLUDED.file_name,
                  source_type = EXCLUDED.source_type,
                  status = EXCLUDED.status,
                  chunk_count = EXCLUDED.chunk_count,
                  error_msg = EXCLUDED.error_msg,
                  file_path = COALESCE(EXCLUDED.file_path, {}.file_path),
                  domain = EXCLUDED.domain,
                  doc_type = EXCLUDED.doc_type,
                  updated_at = now()""", TABLE_IMPORT_RECORD, TABLE_IMPORT_RECORD);
        jdbcTemplate.update(sql,
                StrUtil.truncateUtf8(fileName, 255),
                fileHash,
                sourceType.name().toLowerCase(Locale.ROOT),
                status,
                chunkCount,
                errorMsg,
                filePath,
                meta.domain(),
                meta.docType());
    }

    /**
     * 将 float 向量序列化为 pgvector 字面量 "[a,b,c,...]"。
     * 格式实现统一在 {@link VectorLiterals}（研究记忆仓储共用同一份），
     * 必须使用 Locale.ROOT 格式化，避免中文区域环境小数点差异。
     */
    static String toVectorLiteral(float[] vector) {
        return VectorLiterals.toVectorLiteral(vector);
    }

    private void degradeOnce(String op) {
        if (degradedLogged.compareAndSet(false, true)) {
            log.warn("pgvector 不可用，知识库读操作（{}）降级返回空结果", op);
        }
    }

    /**
     * 待入库的向量块：文本 + 嵌入向量
     */
    public record ChunkWithVector(int index, String text, String heading, float[] vector) {
        public ChunkWithVector(int index, String text, float[] vector) {
            this(index, text, "", vector);
        }
    }

    /**
     * 向量检索命中：来源文件名 + 块序号 + 章节路径 + 内容 + 余弦相似度
     */
    public record VectorHit(String sourceName, String fileHash, int chunkIndex, String heading,
                            String text, double score) {
        public VectorHit(String sourceName, String fileHash, int chunkIndex, String text, double score) {
            this(sourceName, fileHash, chunkIndex, "", text, score);
        }
    }

    /**
     * 导入记录
     */
    public record ImportRecord(String fileName, String fileHash, String sourceType, String status,
                               int chunkCount, String errorMsg, String filePath,
                               String domain, String docType) {
        /** 兼容旧调用：未带标签时按 general/other 处理。 */
        public ImportRecord(String fileName, String fileHash, String sourceType, String status,
                            int chunkCount, String errorMsg, String filePath) {
            this(fileName, fileHash, sourceType, status, chunkCount, errorMsg, filePath,
                    "general", "other");
        }

        public DocMetadata metadata() {
            return new DocMetadata(domain, docType);
        }
    }
}
