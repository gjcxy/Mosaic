package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;

/**
 * memory_record 审计行的公共 SQL：长期记忆与用户偏好共用同一张表的 AUDIT 行。
 */
final class AuditSql {

    private AuditSql() {
    }

    static long insert(JdbcTemplate jdbcTemplate, AuditEntry entry) {
        var sql = """
                INSERT INTO memory_record (record_type, memory_type, memory_key, decision_factors,
                  status, action, memory_id, candidate_id, old_value, new_value, reason, actor, created_at)
                VALUES ('AUDIT', ?, ?, ?::jsonb, 'AUDIT', ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id""";
        var createdAt = entry.getCreatedAt() > 0 ? entry.getCreatedAt() : System.currentTimeMillis();
        var id = jdbcTemplate.queryForObject(sql, Long.class,
                enumName(entry.getMemoryType()),
                entry.getMemoryKey(),
                json(entry.getDecisionFactors()),
                enumName(entry.getAction()),
                entry.getMemoryId(),
                entry.getCandidateId(),
                entry.getOldValue(),
                entry.getNewValue(),
                entry.getReason(),
                entry.getActor(),
                new Timestamp(createdAt));
        var auditId = id == null ? 0L : id;
        entry.setAuditId(auditId);
        return auditId;
    }

    static String json(Object value) {
        return value == null ? null : JSONUtil.toJsonStr(value);
    }

    static String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
