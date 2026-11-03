package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;
import java.util.Optional;

/** 长期语义/情景记忆服务：只处理 SEMANTIC/EPISODIC；偏好在 PreferenceService。 */
public interface LongTermMemoryService {

    RecallResult recall(RecallQuery query);

    WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision);

    Optional<MemoryRecord> get(MemoryRef ref);

    List<MemoryRecord> query(MemoryQuery query);

    List<AuditEntry> audit(MemoryRef ref);

    DeleteResult delete(MemoryRef ref, DeleteRequest request);

    Long auditRejection(MemoryCandidate candidate, AdmissionDecision decision);
}
