package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.VectorLiterals;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 长期记忆单表存储：业务行与 AUDIT 行同在 memory_record；写业务行与写审计在同一事务内。
 * 读失败降级为空，写失败向上抛（由服务层转 FAILED）。
 */
@Slf4j
@Repository
public class LongTermMemoryStore {

    static final String TABLE = "memory_record";
    private static final RowMapper<MemoryRecord> RECORD_MAPPER = LongTermMemoryStore::mapRecord;

    private final JdbcTemplate jdbcTemplate;
    private final VectorStoreConfig.EmbeddingModelConfig embeddingConfig;

    private volatile boolean available = false;
    private final AtomicBoolean degradedLogged = new AtomicBoolean(false);

    public LongTermMemoryStore(JdbcTemplate jdbcTemplate,
                               VectorStoreConfig.EmbeddingModelConfig embeddingConfig) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingConfig = embeddingConfig;
    }

    @PostConstruct
    public void initSchema() {
        var dims = embeddingConfig.getDimensions();
        try {
            // 与 PgVectorRepository 各自幂等创建扩展：Bean 初始化顺序不保证，避免先建表时缺 vector 类型
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute(StrUtil.format("""
                    CREATE TABLE IF NOT EXISTS {} (
                      id BIGSERIAL PRIMARY KEY,
                      record_type VARCHAR(16) NOT NULL,
                      memory_type VARCHAR(16),
                      scope VARCHAR(16),
                      owner_key VARCHAR(128),
                      memory_key VARCHAR(256),
                      task_id VARCHAR(128),
                      conversation_id VARCHAR(128),
                      goal TEXT,
                      value TEXT,
                      summary TEXT,
                      outcome VARCHAR(16),
                      confidence DOUBLE PRECISION,
                      source VARCHAR(32),
                      evidence JSONB,
                      artifact_refs JSONB,
                      decision_factors JSONB,
                      status VARCHAR(16) NOT NULL,
                      version INT NOT NULL DEFAULT 1,
                      valid_from TIMESTAMPTZ,
                      updated_at TIMESTAMPTZ,
                      deleted_at TIMESTAMPTZ,
                      expires_at TIMESTAMPTZ,
                      embedding vector({}),
                      action VARCHAR(16),
                      memory_id BIGINT,
                      candidate_id VARCHAR(128),
                      old_value TEXT,
                      new_value TEXT,
                      reason TEXT,
                      actor VARCHAR(64),
                      created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                    )""", TABLE, dims));
            jdbcTemplate.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_record_semantic
                    ON memory_record (scope, owner_key, memory_key)
                    WHERE record_type='SEMANTIC' AND status='ACTIVE'""");
            jdbcTemplate.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_record_episodic
                    ON memory_record (task_id)
                    WHERE record_type='EPISODIC' AND status='ACTIVE'""");
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_memory_record_query
                    ON memory_record (record_type, status, scope, updated_at)""");
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_memory_record_audit
                    ON memory_record (memory_type, memory_id, created_at)
                    WHERE record_type='AUDIT'""");
            try {
                jdbcTemplate.execute(StrUtil.format("""
                        CREATE INDEX IF NOT EXISTS idx_memory_record_embedding_hnsw
                        ON {} USING hnsw (embedding vector_cosine_ops)
                        WHERE record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE' AND embedding IS NOT NULL""",
                        TABLE));
            } catch (DataAccessException e) {
                log.warn("长期记忆 HNSW 索引创建失败（不影响功能，仅检索变慢）: {}", e.getMessage());
            }
            migrateLegacyResearchMemory();
            this.available = true;
            log.info("长期记忆表初始化成功（dimensions={}）", dims);
        } catch (DataAccessException e) {
            this.available = false;
            log.warn("长期记忆表初始化失败，长期记忆降级不可用（应用照常运行）: {}", e.getMessage());
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    public Optional<MemoryRecord> findActiveSemantic(MemoryScope scope, String ownerKey, String memoryKey) {
        if (!isAvailable() || scope == null || StrUtil.isBlank(ownerKey) || StrUtil.isBlank(memoryKey)) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record
                WHERE record_type='SEMANTIC' AND status='ACTIVE'
                  AND scope = ? AND owner_key = ? AND memory_key = ?
                ORDER BY updated_at DESC LIMIT 1""";
        return queryOne(sql, scope.name(), ownerKey, memoryKey);
    }

    public Optional<MemoryRecord> findEpisodicByTaskId(String taskId) {
        if (!isAvailable() || StrUtil.isBlank(taskId)) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record
                WHERE record_type='EPISODIC' AND status='ACTIVE' AND task_id = ?
                ORDER BY updated_at DESC LIMIT 1""";
        return queryOne(sql, taskId);
    }

    public Optional<MemoryRecord> findById(MemoryType type, long id) {
        if (!isAvailable() || type == null || type == MemoryType.PREFERENCE || id <= 0) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record WHERE id = ? AND record_type = ? LIMIT 1""";
        return queryOne(sql, id, type.name());
    }

    @Transactional
    public MemoryRecord insertRecordWithAudit(MemoryRecord record, float[] embedding, AuditEntry audit) {
        var id = insertRecord(record, embedding);
        record.setId(id);
        audit.setMemoryId(id);
        audit.setAuditId(insertAudit(audit));
        return record;
    }

    @Transactional
    public boolean updateRecordWithAudit(MemoryRecord record, float[] embedding, AuditEntry audit) {
        var sql = """
                UPDATE memory_record SET
                  task_id=?, conversation_id=?, goal=?, value=?, summary=?, outcome=?, confidence=?, source=?,
                  evidence=?::jsonb, artifact_refs=?::jsonb, version=?, valid_from=?, updated_at=?,
                  expires_at=?, embedding=?::vector
                WHERE id=? AND record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE'""";
        var rows = jdbcTemplate.update(sql,
                record.getTaskId(),
                record.getConversationId(),
                record.getGoal(),
                record.getValue(),
                record.getSummary(),
                enumName(record.getOutcome()),
                record.getConfidence(),
                enumName(record.getSource()),
                json(record.getEvidence()),
                json(record.getArtifactRefs()),
                record.getVersion(),
                timestamp(record.getValidFrom()),
                timestamp(record.getUpdatedAt()),
                nullableTimestamp(record.getExpiresAt()),
                embedding == null ? null : VectorLiterals.toVectorLiteral(embedding),
                record.getId());
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(record.getId());
        audit.setAuditId(insertAudit(audit));
        return true;
    }

    @Transactional
    public boolean softDeleteRecordWithAudit(long id, long deletedAt, AuditEntry audit) {
        var rows = jdbcTemplate.update("""
                UPDATE memory_record SET status='DELETED', deleted_at=?
                WHERE id=? AND record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE'""",
                timestamp(deletedAt), id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(insertAudit(audit));
        return true;
    }

    @Transactional
    public boolean purgeRecordWithAudit(long id, AuditEntry audit) {
        var rows = jdbcTemplate.update("""
                DELETE FROM memory_record
                WHERE id=? AND record_type IN ('SEMANTIC','EPISODIC')""", id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(insertAudit(audit));
        return true;
    }

    /**
     * 旧 research_memory 一次性迁入 memory_record 的 EPISODIC 行；表不存在/已迁移时静默跳过。
     */
    void migrateLegacyResearchMemory() {
        try {
            var count = jdbcTemplate.update("""
                    INSERT INTO memory_record (
                      record_type, scope, owner_key, task_id, conversation_id, goal, summary,
                      outcome, confidence, source, status, version, valid_from, updated_at, embedding)
                    SELECT 'EPISODIC', 'GLOBAL', 'global', 'legacy:' || id, scope, task, summary,
                           'SUCCEEDED', 1.0, 'LEGACY', 'ACTIVE', 1, created_at, created_at, embedding
                    FROM research_memory rm
                    WHERE NOT EXISTS (
                      SELECT 1 FROM memory_record mr WHERE mr.task_id = 'legacy:' || rm.id)""");
            if (count > 0) {
                log.info("旧 research_memory 迁移完成（{} 条）", count);
            }
        } catch (DataAccessException e) {
            log.info("旧 research_memory 迁移跳过（表不存在或已迁移）: {}", e.getMessage());
        }
    }

    public long insertAudit(AuditEntry audit) {
        return AuditSql.insert(jdbcTemplate, audit);
    }

    @Transactional
    public int purgeExpiredEpisodic(long cutoff) {
        if (!isAvailable()) {
            return 0;
        }
        var removed = jdbcTemplate.update("""
                DELETE FROM memory_record
                WHERE record_type='EPISODIC' AND updated_at < ?""", timestamp(cutoff));
        if (removed > 0) {
            insertAudit(AuditEntry.builder()
                    .memoryType(MemoryType.EPISODIC)
                    .action(AuditAction.PURGE)
                    .reason("清理过期情景记忆 " + removed + " 条")
                    .actor("system")
                    .createdAt(System.currentTimeMillis())
                    .build());
        }
        return removed;
    }

    @Transactional
    public int purgeExpiredAudit(long cutoff) {
        if (!isAvailable()) {
            return 0;
        }
        var removed = jdbcTemplate.update("""
                DELETE FROM memory_record
                WHERE record_type='AUDIT' AND created_at < ?""", timestamp(cutoff));
        if (removed > 0) {
            insertAudit(AuditEntry.builder()
                    .action(AuditAction.PURGE)
                    .reason("清理过期审计记录 " + removed + " 条")
                    .actor("system")
                    .createdAt(System.currentTimeMillis())
                    .build());
        }
        return removed;
    }

    public List<AuditEntry> findAudit(MemoryType memoryType, long memoryId) {
        if (!isAvailable() || memoryType == null || memoryId <= 0) {
            return List.of();
        }
        var sql = """
                SELECT id, memory_type, memory_id, candidate_id, memory_key, action,
                       old_value, new_value, decision_factors, reason, actor, created_at
                FROM memory_record
                WHERE record_type='AUDIT' AND memory_type=? AND memory_id=?
                ORDER BY created_at ASC, id ASC""";
        try {
            return jdbcTemplate.query(sql, AUDIT_MAPPER, memoryType.name(), memoryId);
        } catch (DataAccessException e) {
            log.warn("长期记忆审计读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("findAudit");
            return List.of();
        }
    }

    public List<MemoryRecord> query(MemoryQuery query) {
        if (!isAvailable() || query == null || query.getType() == MemoryType.PREFERENCE) {
            return List.of();
        }
        var sql = new StringBuilder("""
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record
                WHERE record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE'""");
        var args = new ArrayList<Object>();
        if (query.getType() != null) {
            sql.append(" AND record_type=?");
            args.add(query.getType().name());
        }
        if (query.getScope() != null) {
            sql.append(" AND scope=?");
            args.add(query.getScope().name());
        }
        if (StrUtil.isNotBlank(query.getOwnerKey())) {
            sql.append(" AND owner_key=?");
            args.add(query.getOwnerKey());
        }
        if (StrUtil.isNotBlank(query.getMemoryKey())) {
            sql.append(" AND memory_key=?");
            args.add(query.getMemoryKey());
        }
        if (StrUtil.isNotBlank(query.getKeyword())) {
            sql.append(" AND (value ILIKE ? OR summary ILIKE ? OR goal ILIKE ?)");
            var like = "%" + query.getKeyword() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY updated_at DESC LIMIT ? OFFSET ?");
        args.add(Math.max(1, query.getLimit()));
        args.add(Math.max(0, query.getOffset()));
        try {
            return jdbcTemplate.query(sql.toString(), RECORD_MAPPER, args.toArray());
        } catch (DataAccessException e) {
            log.warn("长期记忆查询失败（降级为空）: {}", e.getMessage());
            degradeOnce("query");
            return List.of();
        }
    }

    public List<RecallHit> recall(float[] queryVector, RecallQuery query) {
        if (!isAvailable()) {
            throw new IllegalStateException("long-term memory unavailable");
        }
        if (query == null || queryVector == null || queryVector.length == 0) {
            return List.of();
        }
        var requested = query.getTypes();
        List<MemoryType> types;
        if (requested == null || requested.isEmpty()) {
            types = List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC);
        } else {
            types = requested.stream()
                    .filter(type -> type == MemoryType.SEMANTIC || type == MemoryType.EPISODIC)
                    .distinct()
                    .toList();
        }
        if (types.isEmpty()) {
            return List.of();
        }
        var sql = new StringBuilder("""
                SELECT id, record_type, memory_key, COALESCE(value, summary) AS hit_value,
                       1 - (embedding <=> ?::vector) AS score, confidence, source, updated_at, evidence
                FROM memory_record
                WHERE record_type IN (""");
        var args = new ArrayList<Object>();
        args.add(VectorLiterals.toVectorLiteral(queryVector));
        for (int i = 0; i < types.size(); i++) {
            if (i > 0) {
                sql.append(',');
            }
            sql.append('?');
            args.add(types.get(i).name());
        }
        sql.append("""
                ) AND status='ACTIVE' AND embedding IS NOT NULL
                  AND 1 - (embedding <=> ?::vector) >= ?""");
        args.add(VectorLiterals.toVectorLiteral(queryVector));
        args.add(query.getMinScore());
        if (StrUtil.isNotBlank(query.getConversationId())) {
            sql.append(" AND (scope='GLOBAL' OR (scope='CONVERSATION' AND owner_key=?))");
            args.add(query.getConversationId());
        } else {
            sql.append(" AND scope='GLOBAL'");
        }
        sql.append(" ORDER BY embedding <=> ?::vector LIMIT ?");
        args.add(VectorLiterals.toVectorLiteral(queryVector));
        args.add(Math.max(1, query.getTopK()));
        return jdbcTemplate.query(sql.toString(), HIT_MAPPER, args.toArray());
    }

    private static final RowMapper<AuditEntry> AUDIT_MAPPER = LongTermMemoryStore::mapAudit;

    private static final RowMapper<RecallHit> HIT_MAPPER = (rs, rowNum) -> RecallHit.builder()
            .type(enumOf(MemoryType.class, rs.getString("record_type")))
            .id(rs.getLong("id"))
            .memoryKey(rs.getString("memory_key"))
            .value(rs.getString("hit_value"))
            .score(rs.getDouble("score"))
            .confidence(rs.getDouble("confidence"))
            .source(enumOf(MemorySource.class, rs.getString("source")))
            .updatedAt(epoch(rs.getTimestamp("updated_at")))
            .evidence(readEvidence(rs.getString("evidence")))
            .build();

    private static AuditEntry mapAudit(ResultSet rs, int rowNum) throws SQLException {
        return AuditEntry.builder()
                .auditId(rs.getLong("id"))
                .memoryType(enumOf(MemoryType.class, rs.getString("memory_type")))
                .memoryId(nullableLong(rs, "memory_id"))
                .candidateId(rs.getString("candidate_id"))
                .memoryKey(rs.getString("memory_key"))
                .action(enumOf(AuditAction.class, rs.getString("action")))
                .oldValue(rs.getString("old_value"))
                .newValue(rs.getString("new_value"))
                .decisionFactors(readDecisionFactors(rs.getString("decision_factors")))
                .reason(rs.getString("reason"))
                .actor(rs.getString("actor"))
                .createdAt(epoch(rs.getTimestamp("created_at")))
                .build();
    }

    private static AuditEntry.DecisionFactors readDecisionFactors(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, AuditEntry.DecisionFactors.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        var value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private long insertRecord(MemoryRecord record, float[] embedding) {
        var sql = """
                INSERT INTO memory_record (
                  record_type, scope, owner_key, memory_key, task_id, conversation_id, goal, value, summary,
                  outcome, confidence, source, evidence, artifact_refs, status, version, valid_from, updated_at,
                  expires_at, embedding)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?::vector)
                RETURNING id""";
        var id = jdbcTemplate.queryForObject(sql, Long.class,
                enumName(record.getRecordType()),
                record.getScope() == null ? null : record.getScope().name(),
                record.getOwnerKey(),
                record.getMemoryKey(),
                record.getTaskId(),
                record.getConversationId(),
                record.getGoal(),
                record.getValue(),
                record.getSummary(),
                enumName(record.getOutcome()),
                record.getConfidence(),
                enumName(record.getSource()),
                json(record.getEvidence()),
                json(record.getArtifactRefs()),
                record.getStatus() == null ? MemoryStatus.ACTIVE.name() : record.getStatus().name(),
                record.getVersion() <= 0 ? 1 : record.getVersion(),
                timestamp(record.getValidFrom()),
                timestamp(record.getUpdatedAt()),
                nullableTimestamp(record.getExpiresAt()),
                embedding == null ? null : VectorLiterals.toVectorLiteral(embedding));
        return id == null ? 0L : id;
    }

    private Optional<MemoryRecord> queryOne(String sql, Object... args) {
        try {
            var rows = jdbcTemplate.query(sql, RECORD_MAPPER, args);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
        } catch (DataAccessException e) {
            log.warn("长期记忆读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("read");
            return Optional.empty();
        }
    }

    private static MemoryRecord mapRecord(ResultSet rs, int rowNum) throws SQLException {
        return MemoryRecord.builder()
                .id(rs.getLong("id"))
                .recordType(enumOf(MemoryRecordType.class, rs.getString("record_type")))
                .scope(enumOf(MemoryScope.class, rs.getString("scope")))
                .ownerKey(rs.getString("owner_key"))
                .memoryKey(rs.getString("memory_key"))
                .taskId(rs.getString("task_id"))
                .conversationId(rs.getString("conversation_id"))
                .goal(rs.getString("goal"))
                .value(rs.getString("value"))
                .summary(rs.getString("summary"))
                .outcome(enumOf(TaskStatus.class, rs.getString("outcome")))
                .confidence(rs.getDouble("confidence"))
                .source(enumOf(MemorySource.class, rs.getString("source")))
                .evidence(readEvidence(rs.getString("evidence")))
                .artifactRefs(readStrings(rs.getString("artifact_refs")))
                .version(rs.getInt("version"))
                .status(enumOf(MemoryStatus.class, rs.getString("status")))
                .validFrom(epoch(rs.getTimestamp("valid_from")))
                .updatedAt(epoch(rs.getTimestamp("updated_at")))
                .deletedAt(nullableEpoch(rs.getTimestamp("deleted_at")))
                .expiresAt(nullableEpoch(rs.getTimestamp("expires_at")))
                .build();
    }

    static List<EvidenceRef> readEvidence(String json) {
        if (StrUtil.isBlank(json)) {
            return List.of();
        }
        try {
            return JSONUtil.toList(json, EvidenceRef.class);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    static List<String> readStrings(String json) {
        if (StrUtil.isBlank(json)) {
            return List.of();
        }
        try {
            return JSONUtil.toList(json, String.class);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        if (StrUtil.isBlank(value)) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static String json(Object value) {
        return value == null ? null : JSONUtil.toJsonStr(value);
    }

    private static long epoch(Timestamp timestamp) {
        return timestamp == null ? 0L : timestamp.getTime();
    }

    private static Long nullableEpoch(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.getTime();
    }

    private static Timestamp timestamp(long millis) {
        return new Timestamp(millis);
    }

    private static Timestamp nullableTimestamp(Long millis) {
        return millis == null ? null : new Timestamp(millis);
    }

    private void degradeOnce(String op) {
        if (degradedLogged.compareAndSet(false, true)) {
            log.warn("长期记忆库不可用，读操作（{}）降级返回空结果", op);
        }
    }
}
