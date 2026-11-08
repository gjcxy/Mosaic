package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceKey;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceOwners;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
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
 * 用户偏好非向量存储：user_preference 存当前值，变更/删除审计写 memory_record 的 AUDIT 行。
 */
@Slf4j
@Repository
public class PreferenceStore {

    private static final RowMapper<UserPreference> MAPPER = PreferenceStore::mapPreference;

    private final JdbcTemplate jdbcTemplate;
    private volatile boolean available = false;
    private final AtomicBoolean degradedLogged = new AtomicBoolean(false);

    public PreferenceStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void initSchema() {
        try {
            // DDL 由 Flyway 托管；偏好写入审计依赖 memory_record，两张表都必须在
            var tablesExist = jdbcTemplate.queryForObject("""
                    SELECT to_regclass('public.user_preference') IS NOT NULL
                       AND to_regclass('public.memory_record') IS NOT NULL""", Boolean.class);
            this.available = Boolean.TRUE.equals(tablesExist);
            if (this.available) {
                log.info("用户偏好表初始化成功");
            } else {
                log.warn("用户偏好表或审计表不存在（Flyway 未执行或失败），偏好功能降级不可用");
            }
        } catch (DataAccessException e) {
            this.available = false;
            log.warn("用户偏好表健康检查失败，偏好功能降级不可用（应用照常运行）: {}", e.getMessage());
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    public Optional<UserPreference> findActive(PreferenceKey key) {
        if (!isAvailable() || key == null || !key.isValid()) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference
                WHERE status='ACTIVE' AND scope=? AND owner_key=? AND pref_key=?
                ORDER BY updated_at DESC LIMIT 1""";
        return queryOne(sql, key.scope().name(), key.ownerKey(), key.prefKey());
    }

    public Optional<UserPreference> findById(long id) {
        if (!isAvailable() || id <= 0) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference WHERE id = ? LIMIT 1""";
        return queryOne(sql, id);
    }

    public List<UserPreference> loadActive(PreferenceOwners owners) {
        if (!isAvailable() || owners == null || !owners.hasAny()) {
            return List.of();
        }
        var conversationOwner = owners.conversationOwner();
        var globalOwner = owners.globalOwner();
        var hasConversation = StrUtil.isNotBlank(conversationOwner);
        var hasGlobal = StrUtil.isNotBlank(globalOwner);
        if (!hasConversation && !hasGlobal) {
            return List.of();
        }
        var sql = new StringBuilder("""
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference
                WHERE status='ACTIVE' AND (""");
        var args = new ArrayList<Object>();
        if (hasConversation) {
            sql.append("(scope='CONVERSATION' AND owner_key=?)");
            args.add(conversationOwner);
        }
        if (hasGlobal) {
            if (hasConversation) {
                sql.append(" OR ");
            }
            sql.append("(scope='GLOBAL' AND owner_key=?)");
            args.add(globalOwner);
        }
        sql.append(") ORDER BY pref_key ASC, updated_at DESC");
        try {
            return jdbcTemplate.query(sql.toString(), MAPPER, args.toArray());
        } catch (DataAccessException e) {
            log.warn("用户偏好读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("loadActive");
            return List.of();
        }
    }

    public List<UserPreference> queryActive(PreferenceQuery query) {
        if (!isAvailable() || query == null || !query.isValid()) {
            return List.of();
        }
        var scope = query.scope();
        var ownerKey = query.ownerKey();
        var sql = new StringBuilder("""
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference
                WHERE status='ACTIVE' AND owner_key=?""");
        var args = new ArrayList<Object>();
        args.add(ownerKey);
        if (scope != null) {
            sql.append(" AND scope=?");
            args.add(scope.name());
        }
        sql.append(" ORDER BY scope ASC, pref_key ASC");
        try {
            return jdbcTemplate.query(sql.toString(), MAPPER, args.toArray());
        } catch (DataAccessException e) {
            log.warn("用户偏好查询失败（降级为空）: {}", e.getMessage());
            degradeOnce("queryActive");
            return List.of();
        }
    }

    @Transactional
    public UserPreference insertWithAudit(UserPreference preference, AuditEntry audit) {
        var sql = """
                INSERT INTO user_preference (scope, owner_key, pref_key, pref_value, confidence, source,
                  evidence, version, status, valid_from, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                RETURNING id""";
        var id = jdbcTemplate.queryForObject(sql, Long.class,
                preference.getScope().name(),
                preference.getOwnerKey(),
                preference.getPrefKey(),
                preference.getPrefValue(),
                preference.getConfidence(),
                preference.getSource().name(),
                json(preference.getEvidence()),
                preference.getVersion() <= 0 ? 1 : preference.getVersion(),
                preference.getStatus() == null ? MemoryStatus.ACTIVE.name() : preference.getStatus().name(),
                timestamp(preference.getValidFrom()),
                timestamp(preference.getUpdatedAt()));
        preference.setId(id == null ? 0L : id);
        audit.setMemoryId(preference.getId());
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return preference;
    }

    @Transactional
    public boolean updateWithAudit(UserPreference preference, AuditEntry audit) {
        var sql = """
                UPDATE user_preference SET pref_value=?, confidence=?, source=?, evidence=?::jsonb,
                  version=?, valid_from=?, updated_at=?
                WHERE id=? AND status='ACTIVE'""";
        var rows = jdbcTemplate.update(sql,
                preference.getPrefValue(),
                preference.getConfidence(),
                preference.getSource().name(),
                json(preference.getEvidence()),
                preference.getVersion(),
                timestamp(preference.getValidFrom()),
                timestamp(preference.getUpdatedAt()),
                preference.getId());
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(preference.getId());
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return true;
    }

    @Transactional
    public boolean softDeleteWithAudit(long id, long deletedAt, AuditEntry audit) {
        var rows = jdbcTemplate.update("""
                UPDATE user_preference SET status='DELETED', deleted_at=?
                WHERE id=? AND status='ACTIVE'""", timestamp(deletedAt), id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return true;
    }

    @Transactional
    public boolean purgeWithAudit(long id, AuditEntry audit) {
        var rows = jdbcTemplate.update("DELETE FROM user_preference WHERE id=?", id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return true;
    }

    public List<AuditEntry> findAudit(long id) {
        if (!isAvailable() || id <= 0) {
            return List.of();
        }
        var sql = """
                SELECT id, memory_type, memory_id, candidate_id, memory_key, action,
                       old_value, new_value, decision_factors, reason, actor, created_at
                FROM memory_record
                WHERE record_type='AUDIT' AND memory_type='PREFERENCE' AND memory_id=?
                ORDER BY created_at ASC, id ASC""";
        try {
            return jdbcTemplate.query(sql, (rs, rowNum) -> AuditEntry.builder()
                    .auditId(rs.getLong("id"))
                    .memoryType(MemoryType.PREFERENCE)
                    .memoryId(id)
                    .candidateId(rs.getString("candidate_id"))
                    .memoryKey(rs.getString("memory_key"))
                    .action(enumOf(AuditAction.class, rs.getString("action")))
                    .oldValue(rs.getString("old_value"))
                    .newValue(rs.getString("new_value"))
                    .decisionFactors(readDecisionFactors(rs.getString("decision_factors")))
                    .reason(rs.getString("reason"))
                    .actor(rs.getString("actor"))
                    .createdAt(epoch(rs.getTimestamp("created_at")))
                    .build(), id);
        } catch (DataAccessException e) {
            log.warn("偏好审计读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("findAudit");
            return List.of();
        }
    }

    private Optional<UserPreference> queryOne(String sql, Object... args) {
        try {
            var rows = jdbcTemplate.query(sql, MAPPER, args);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
        } catch (DataAccessException e) {
            log.warn("用户偏好读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("read");
            return Optional.empty();
        }
    }

    private static UserPreference mapPreference(ResultSet rs, int rowNum) throws SQLException {
        return UserPreference.builder()
                .id(rs.getLong("id"))
                .scope(enumOf(MemoryScope.class, rs.getString("scope")))
                .ownerKey(rs.getString("owner_key"))
                .prefKey(rs.getString("pref_key"))
                .prefValue(rs.getString("pref_value"))
                .confidence(rs.getDouble("confidence"))
                .source(enumOf(MemorySource.class, rs.getString("source")))
                .evidence(readEvidence(rs.getString("evidence")))
                .version(rs.getInt("version"))
                .status(enumOf(MemoryStatus.class, rs.getString("status")))
                .validFrom(epoch(rs.getTimestamp("valid_from")))
                .updatedAt(epoch(rs.getTimestamp("updated_at")))
                .deletedAt(rs.getTimestamp("deleted_at") == null
                        ? null : rs.getTimestamp("deleted_at").getTime())
                .build();
    }

    private static List<EvidenceRef> readEvidence(String json) {
        if (StrUtil.isBlank(json)) {
            return List.of();
        }
        try {
            return JSONUtil.toList(json, EvidenceRef.class);
        } catch (RuntimeException e) {
            return List.of();
        }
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

    private static String json(Object value) {
        return value == null ? null : JSONUtil.toJsonStr(value);
    }

    private static Timestamp timestamp(long millis) {
        return new Timestamp(millis);
    }

    private static long epoch(Timestamp timestamp) {
        return timestamp == null ? 0L : timestamp.getTime();
    }

    private void degradeOnce(String op) {
        if (degradedLogged.compareAndSet(false, true)) {
            log.warn("用户偏好库不可用，读操作（{}）降级返回空结果", op);
        }
    }
}
