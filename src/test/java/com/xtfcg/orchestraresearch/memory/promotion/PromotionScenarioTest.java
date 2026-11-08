package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PromotionScenarioTest {

    private PromotionProperties props;
    private DefaultAdmissionService admission;
    private DefaultPromotionService promotionService;

    @BeforeEach
    void setUp() {
        props = new PromotionProperties();
        admission = new DefaultAdmissionService(props);
        promotionService = new DefaultPromotionService(
                new DefaultMemoryCandidateExtractor(), admission, props);
    }

    private static SessionState session() {
        return SessionState.builder().conversationId("conv-1").lastTaskId("task-1").build();
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("依据").observedAt(1L).build();
    }

    private static MemoryCandidate candidate(MemoryType type, MemorySource source, String memoryKey,
                                             String value, double confidence, boolean temporary) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(type)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey(memoryKey)
                .value(value)
                .summary(value)
                .confidence(confidence)
                .source(source)
                .evidence(List.of(evidence()))
                .temporary(temporary)
                .observedAt(1L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static List<String> failedRuleIds(AdmissionDecision decision) {
        return decision.getRuleResults().stream()
                .filter(rule -> !rule.isPassed())
                .map(AdmissionDecision.RuleResult::getRuleId)
                .toList();
    }

    @Test
    void explicitPreferenceIsAccepted() {
        var decision = admission.evaluate(candidate(MemoryType.PREFERENCE,
                MemorySource.USER_EXPLICIT, "report.language", "以后报告都用中文", 0.95, false), session());

        assertThat(decision.isAccepted()).isTrue();
    }

    @Test
    void toolVerifiedFactIsAccepted() {
        var decision = admission.evaluate(candidate(MemoryType.SEMANTIC,
                MemorySource.VERIFIED_TOOL, "market.size", "2026 年销量增长 30%", 0.9, false), session());

        assertThat(decision.isAccepted()).isTrue();
    }

    @Test
    void chitchatIsRejected() {
        var decision = admission.evaluate(candidate(MemoryType.SEMANTIC,
                MemorySource.CHITCHAT, "greeting", "你好", 0.9, false), session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision))
                .contains(AdmissionRuleIds.SOURCE_TRUST, AdmissionRuleIds.NO_CHITCHAT);
    }

    @Test
    void modelGuessWithoutEvidenceIsRejected() {
        var guess = MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("可能增长 50%")
                .summary("可能增长 50%")
                .confidence(0.9)
                .source(MemorySource.MODEL_INFERENCE)
                .evidence(List.of())
                .temporary(false)
                .observedAt(1L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();

        var decision = admission.evaluate(guess, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision))
                .contains(AdmissionRuleIds.EVIDENCE_REQUIRED, AdmissionRuleIds.SOURCE_TRUST);
    }

    @Test
    void oneOffTemporaryRequestIsRejected() {
        var decision = admission.evaluate(candidate(MemoryType.SEMANTIC,
                MemorySource.USER_EXPLICIT, "report.count", "这次先给我 3 条", 0.95, true), session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).containsExactly(AdmissionRuleIds.NOT_TEMPORARY);
    }

    @Test
    void temporaryPreferenceIsRejected() {
        var decision = admission.evaluate(candidate(MemoryType.PREFERENCE,
                MemorySource.USER_EXPLICIT, "report.language", "这次用英文", 0.95, true), session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).containsExactly(AdmissionRuleIds.NOT_TEMPORARY);
    }

    @Test
    void endToEndPromotionAcceptsExtractedCandidates() {
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .goal("调研新能源汽车")
                .facts(List.of(TaskState.Fact.builder()
                        .key("market.size").text("2026 年销量增长 30%")
                        .evidenceRefs(List.of(evidence()))
                        .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                        .observedAt(1L).build()))
                .build();
        var outcome = TaskOutcome.builder()
                .finalResult("研究报告正文")
                .artifactRefs(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.REPORT).ref("artifact://r1").observedAt(2L).build()))
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .lastTaskId("task-1")
                .activeConstraints(List.of(TaskState.Constraint.builder()
                        .id("c1").text("以后报告都用中文")
                        .source(MemorySource.USER_EXPLICIT)
                        .evidenceRefs(List.of(evidence()))
                        .temporary(false).observedAt(3L).build()))
                .build();

        var result = promotionService.promote(outcome, task, session);

        assertThat(result.getItems()).hasSize(3);
        assertThat(result.acceptedCandidates()).hasSize(3);
    }
}
