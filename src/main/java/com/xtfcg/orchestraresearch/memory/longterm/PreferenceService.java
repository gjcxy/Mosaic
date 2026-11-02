package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;

/** 用户偏好服务：独立于向量记忆，固定注入时按 scope 优先级取值。 */
public interface PreferenceService {

    List<UserPreference> load(String conversationId, String userId);

    List<UserPreference> query(MemoryScope scope, String ownerKey);

    WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision);

    DeleteResult delete(long id, String actor, String reason, boolean purge);

    List<AuditEntry> audit(long id);
}
