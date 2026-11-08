package com.xtfcg.orchestraresearch.memory.api.audit;

import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
/** 审计变更内容：变更前后的值、原因与操作者。 */
public record AuditChange(Long memoryId, String oldValue, String newValue,
                          String reason, String actor) {

    public static AuditChange insert(String newValue, String reason, String actor) {
        return new AuditChange(null, null, newValue, reason, actor);
    }

    public static AuditChange update(Long memoryId, String oldValue, String newValue,
                                     String reason, String actor) {
        return new AuditChange(memoryId, oldValue, newValue, reason, actor);
    }

    public static AuditChange reject(Long memoryId, String oldValue, String newValue,
                                     String reason, String actor) {
        return new AuditChange(memoryId, oldValue, newValue, reason, actor);
    }

    public static AuditChange delete(Long memoryId, String oldValue, String reason, String actor) {
        return new AuditChange(memoryId, oldValue, null, reason, actor);
    }

    public static AuditChange forRecord(MemoryRecord record, String reason, String actor) {
        var oldValue = record.getValue() == null ? record.getSummary() : record.getValue();
        return delete(record.getId(), oldValue, reason, actor);
    }

    public static AuditChange forPreference(UserPreference preference, String reason, String actor) {
        return delete(preference.getId(), preference.getPrefValue(), reason, actor);
    }
}
