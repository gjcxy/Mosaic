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

    public long insertAudit(AuditEntry audit) {
        return AuditSql.insert(jdbcTemplate, audit);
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
