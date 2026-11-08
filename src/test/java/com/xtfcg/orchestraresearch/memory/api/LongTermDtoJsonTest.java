package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.audit.AuditAction;
import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecordType;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LongTermDtoJsonTest {

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("以后报告都用中文")
                .observedAt(1L)
                .build();
    }

    @Test
    void candidateRoundTrip() {
        var original = MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("user-1")
                .memoryKey("report.language")
                .value("中文")
                .summary("报告默认中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(2L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .userId("user-1")
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), MemoryCandidate.class);

        assertThat(restored.getType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(restored.getScope()).isEqualTo(MemoryScope.GLOBAL);
        assertThat(restored.getUserId()).isEqualTo("user-1");
        assertThat(restored.getMemoryKey()).isEqualTo("report.language");
        assertThat(restored.getEvidence()).hasSize(1);
        assertThat(restored.getEvidence().get(0).getKind()).isEqualTo(EvidenceKind.MESSAGE);
    }

    @Test
    void admissionDecisionRoundTrip() {
        var original = AdmissionDecision.builder()
                .candidateId("cand-1")
                .accepted(true)
                .outcome(AdmissionOutcome.ACCEPT)
                .ruleResults(List.of(AdmissionDecision.RuleResult.builder()
                        .ruleId("EVIDENCE_REQUIRED").passed(true).reason("有原文引用").build()))
                .reason("用户明确表达")
                .decidedAt(3L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), AdmissionDecision.class);

        assertThat(restored.isAccepted()).isTrue();
        assertThat(restored.getOutcome()).isEqualTo(AdmissionOutcome.ACCEPT);
        assertThat(restored.getRuleResults().get(0).getRuleId()).isEqualTo("EVIDENCE_REQUIRED");
    }

    @Test
    void memoryRecordAndAuditRoundTrip() {
        var record = MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("global")
                .memoryKey("report.language")
                .value("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(4L)
                .updatedAt(5L)
                .build();

        var restoredRecord = JSONUtil.toBean(JSONUtil.toJsonStr(record), MemoryRecord.class);
        assertThat(restoredRecord.getRecordType()).isEqualTo(MemoryRecordType.SEMANTIC);
        assertThat(restoredRecord.getMemoryKey()).isEqualTo("report.language");
        assertThat(restoredRecord.getEvidence()).hasSize(1);

        var audit = AuditEntry.builder()
                .auditId(11L)
                .memoryType(MemoryType.SEMANTIC)
                .memoryId(10L)
                .candidateId("cand-1")
                .memoryKey("report.language")
                .action(AuditAction.INSERT)
                .newValue("中文")
                .decisionFactors(AuditEntry.DecisionFactors.builder()
                        .sourceCredibility(1.0).confidence(0.95).observedAt(2L).evidenceCount(1).build())
                .reason("准入通过")
                .actor("system")
                .createdAt(6L)
                .build();

        var restoredAudit = JSONUtil.toBean(JSONUtil.toJsonStr(audit), AuditEntry.class);
        assertThat(restoredAudit.getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(restoredAudit.getDecisionFactors().getEvidenceCount()).isEqualTo(1);
    }

    @Test
    void userPreferenceRoundTrip() {
        var original = UserPreference.builder()
                .id(20L)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("user-1")
                .prefKey("report.language")
                .prefValue("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(7L)
                .updatedAt(8L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), UserPreference.class);

        assertThat(restored.getScope()).isEqualTo(MemoryScope.GLOBAL);
        assertThat(restored.getOwnerKey()).isEqualTo("user-1");
        assertThat(restored.getPrefKey()).isEqualTo("report.language");
        assertThat(restored.getPrefValue()).isEqualTo("中文");
        assertThat(restored.getStatus()).isEqualTo(MemoryStatus.ACTIVE);
    }
}
