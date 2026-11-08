package com.xtfcg.orchestraresearch.memory.api.audit;

/** 长期记忆审计动作：插入、更新、删除、拒绝、清理。 */
public enum AuditAction {
    INSERT, UPDATE, DELETE, REJECT, PURGE
}
