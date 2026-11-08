package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditChange;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuditEntriesTest {

    private static EvidenceRef evidence() {
        return EvidenceRef.builder().kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build();
    }

    @Test
    void fromCandidateCarriesDecisionFactors() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .memoryKey("market.size")
                .source(MemorySource.VERIFIED_TOOL)
                .confidence(0.9)
                .observedAt(100L)
                .evidence(List.of(evidence()))
                .build();

        var audit = AuditEntries.fromCandidate(candidate, AuditAction.INSERT,
                AuditChange.insert("增长 30%", "准入通过", "system"));

        assertThat(audit.getMemoryType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(audit.getCandidateId()).isEqualTo("cand-1");
        assertThat(audit.getMemoryKey()).isEqualTo("market.size");
        assertThat(audit.getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(audit.getNewValue()).isEqualTo("增长 30%");
        assertThat(audit.getDecisionFactors().getSourceCredibility()).isEqualTo(4.0);
        assertThat(audit.getDecisionFactors().getConfidence()).isEqualTo(0.9);
        assertThat(audit.getDecisionFactors().getObservedAt()).isEqualTo(100L);
        assertThat(audit.getDecisionFactors().getEvidenceCount()).isEqualTo(1);
    }

    @Test
    void fromRecordAndPreferenceRecordUseStoredValues() {
        var record = MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.EPISODIC)
                .memoryKey(null)
                .value(null)
                .summary("报告正文")
                .source(MemorySource.REPORT_ARTIFACT)
                .confidence(1.0)
                .validFrom(100L)
                .evidence(List.of(evidence()))
                .build();

        var recordAudit = AuditEntries.fromRecord(record, AuditAction.DELETE,
                AuditChange.forRecord(record, "删除", "admin"));
        assertThat(recordAudit.getMemoryType()).isEqualTo(MemoryType.EPISODIC);
        assertThat(recordAudit.getMemoryId()).isEqualTo(10L);
        assertThat(recordAudit.getOldValue()).isEqualTo("报告正文");
        assertThat(recordAudit.getActor()).isEqualTo("admin");

        var preference = UserPreference.builder()
                .id(20L)
                .prefKey("report.language")
                .prefValue("中文")
                .source(MemorySource.USER_EXPLICIT)
                .confidence(0.95)
                .validFrom(200L)
                .evidence(List.of(evidence()))
                .build();
        var preferenceAudit = AuditEntries.fromPreferenceRecord(preference, AuditAction.PURGE,
                AuditChange.forPreference(preference, "物理删除", "admin"));
        assertThat(preferenceAudit.getMemoryType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(preferenceAudit.getMemoryKey()).isEqualTo("report.language");
        assertThat(preferenceAudit.getOldValue()).isEqualTo("中文");
        assertThat(preferenceAudit.getAction()).isEqualTo(AuditAction.PURGE);
    }
}
