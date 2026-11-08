package com.xtfcg.orchestraresearch.memory.longterm;


import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditChange;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import java.util.List;

/**
 * 审计条目构造：统一补齐裁决因子，保证长期记忆与偏好的审计形状一致。
 */
public final class AuditEntries {

    private AuditEntries() {
    }

    public static AuditEntry fromCandidate(MemoryCandidate candidate, AuditAction action,
                                           AuditChange change) {
        return AuditEntry.builder()
                .memoryType(candidate.getType())
                .memoryId(change.memoryId())
                .candidateId(candidate.getCandidateId())
                .memoryKey(candidate.getMemoryKey())
                .action(action)
                .oldValue(change.oldValue())
                .newValue(change.newValue())
                .decisionFactors(factors(candidate.getSource(), candidate.getConfidence(),
                        candidate.getObservedAt(), size(candidate.getEvidence())))
                .reason(change.reason())
                .actor(change.actor())
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromRecord(MemoryRecord record, AuditAction action, AuditChange change) {
        var memoryType = record.getRecordType() == MemoryRecordType.EPISODIC
                ? MemoryType.EPISODIC : MemoryType.SEMANTIC;
        return AuditEntry.builder()
                .memoryType(memoryType)
                .memoryId(record.getId())
                .memoryKey(record.getMemoryKey())
                .action(action)
                .oldValue(change.oldValue())
                .decisionFactors(factors(record.getSource(), record.getConfidence(),
                        record.getValidFrom(), size(record.getEvidence())))
                .reason(change.reason())
                .actor(change.actor())
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromPreference(MemoryCandidate candidate, AuditAction action,
                                            AuditChange change) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(change.memoryId())
                .candidateId(candidate.getCandidateId())
                .memoryKey(candidate.getMemoryKey())
                .action(action)
                .oldValue(change.oldValue())
                .newValue(change.newValue())
                .decisionFactors(factors(candidate.getSource(), candidate.getConfidence(),
                        candidate.getObservedAt(), size(candidate.getEvidence())))
                .reason(change.reason())
                .actor(change.actor())
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromPreferenceRecord(UserPreference preference, AuditAction action,
                                                  AuditChange change) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(preference.getId())
                .memoryKey(preference.getPrefKey())
                .action(action)
                .oldValue(change.oldValue())
                .decisionFactors(factors(preference.getSource(), preference.getConfidence(),
                        preference.getValidFrom(), size(preference.getEvidence())))
                .reason(change.reason())
                .actor(change.actor())
                .createdAt(System.currentTimeMillis())
                .build();
    }

    private static AuditEntry.DecisionFactors factors(MemorySource source, double confidence,
                                                      long observedAt, int evidenceCount) {
        return AuditEntry.DecisionFactors.builder()
                .sourceCredibility(source == null ? 0 : source.rank())
                .confidence(confidence)
                .observedAt(observedAt)
                .evidenceCount(evidenceCount)
                .build();
    }

    private static int size(List<EvidenceRef> evidence) {
        return evidence == null ? 0 : evidence.size();
    }
}
