package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;

/**
 * 审计条目构造：统一补齐裁决因子，保证长期记忆与偏好的审计形状一致。
 */
public final class AuditEntries {

    private AuditEntries() {
    }

    public static AuditEntry fromCandidate(MemoryCandidate candidate, AuditAction action, Long memoryId,
                                           String oldValue, String newValue, String reason, String actor) {
        return AuditEntry.builder()
                .memoryType(candidate.getType())
                .memoryId(memoryId)
                .candidateId(candidate.getCandidateId())
                .memoryKey(candidate.getMemoryKey())
                .action(action)
                .oldValue(oldValue)
                .newValue(newValue)
                .decisionFactors(factors(candidate.getSource(), candidate.getConfidence(),
                        candidate.getObservedAt(), size(candidate.getEvidence())))
                .reason(reason)
                .actor(actor)
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromRecord(MemoryRecord record, AuditAction action, String reason, String actor) {
        var memoryType = record.getRecordType() == MemoryRecordType.EPISODIC
                ? MemoryType.EPISODIC : MemoryType.SEMANTIC;
        return AuditEntry.builder()
                .memoryType(memoryType)
                .memoryId(record.getId())
                .memoryKey(record.getMemoryKey())
                .action(action)
                .oldValue(content(record))
                .decisionFactors(factors(record.getSource(), record.getConfidence(),
                        record.getValidFrom(), size(record.getEvidence())))
                .reason(reason)
                .actor(actor)
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromPreference(MemoryCandidate candidate, Long memoryId, AuditAction action,
                                            String oldValue, String newValue, String reason) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(memoryId)
                .candidateId(candidate.getCandidateId())
                .memoryKey(candidate.getMemoryKey())
                .action(action)
                .oldValue(oldValue)
                .newValue(newValue)
                .decisionFactors(factors(candidate.getSource(), candidate.getConfidence(),
                        candidate.getObservedAt(), size(candidate.getEvidence())))
                .reason(reason)
                .actor("system")
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromPreferenceRecord(UserPreference preference, AuditAction action,
                                                  String reason, String actor) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(preference.getId())
                .memoryKey(preference.getPrefKey())
                .action(action)
                .oldValue(preference.getPrefValue())
                .decisionFactors(factors(preference.getSource(), preference.getConfidence(),
                        preference.getValidFrom(), size(preference.getEvidence())))
                .reason(reason)
                .actor(actor)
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

    private static String content(MemoryRecord record) {
        return record.getValue() == null ? record.getSummary() : record.getValue();
    }
}
