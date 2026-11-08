package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.shared.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultAdmissionServiceTest {

    private PromotionProperties props;
    private DefaultAdmissionService service;

    @BeforeEach
    void setUp() {
        props = new PromotionProperties();
        service = new DefaultAdmissionService(props);
    }

    private static SessionState session() {
        return SessionState.builder().conversationId("conv-1").build();
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("依据")
                .observedAt(1L)
                .build();
    }

    private static MemoryCandidate candidate(MemoryType type, MemorySource source, String memoryKey,
                                             double confidence, boolean temporary) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(type)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey(memoryKey)
                .value("值")
                .summary("摘要")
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
    void acceptsExplicitPreferenceWithEvidence() {
        var decision = service.evaluate(
                candidate(MemoryType.PREFERENCE, MemorySource.USER_EXPLICIT, "report.language", 0.95, false),
                session());

        assertThat(decision.isAccepted()).isTrue();
        assertThat(decision.getOutcome()).isEqualTo(AdmissionOutcome.ACCEPT);
        assertThat(decision.getReason()).isEqualTo("全部规则通过");
        assertThat(decision.getRuleResults()).extracting(AdmissionDecision.RuleResult::getRuleId)
                .containsExactlyElementsOf(AdmissionRuleIds.ALL);
    }

    @Test
    void acceptsToolVerifiedSemanticFact() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, "market.size", 0.9, false),
                session());

        assertThat(decision.isAccepted()).isTrue();
    }

    @Test
    void rejectsMissingEvidence() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .memoryKey("market.size").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of()).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.EVIDENCE_REQUIRED);
    }

    @Test
    void rejectsSemanticWithoutKey() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, " ", 0.9, false),
                session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.KEY_REQUIRED);
    }

    @Test
    void rejectsEpisodicWithoutOriginTask() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.EPISODIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .summary("摘要").confidence(0.9).source(MemorySource.REPORT_ARTIFACT)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId(null).originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.KEY_REQUIRED);
    }

    @Test
    void rejectsModelInferenceAndChitchatSources() {
        var guess = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.MODEL_INFERENCE, "k", 0.9, false),
                session());
        var chitchat = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.CHITCHAT, "k", 0.9, false),
                session());

        assertThat(failedRuleIds(guess)).contains(AdmissionRuleIds.SOURCE_TRUST);
        assertThat(failedRuleIds(chitchat)).contains(AdmissionRuleIds.SOURCE_TRUST);
    }

    @Test
    void rejectsLegacySource() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.LEGACY, "k", 0.9, false),
                session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.SOURCE_TRUST);
    }

    @Test
    void rejectsPreferenceFromNonExplicitSource() {
        var decision = service.evaluate(
                candidate(MemoryType.PREFERENCE, MemorySource.USER_CONFIRMED, "report.language", 0.95, false),
                session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.PREFERENCE_CONSENT);
    }

    @Test
    void rejectsLowConfidenceByType() {
        var semantic = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, "k", 0.79, false), session());
        var episodic = service.evaluate(
                candidate(MemoryType.EPISODIC, MemorySource.REPORT_ARTIFACT, null, 0.59, false), session());
        var preference = service.evaluate(
                candidate(MemoryType.PREFERENCE, MemorySource.USER_EXPLICIT, "k", 0.89, false), session());

        assertThat(failedRuleIds(semantic)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
        assertThat(failedRuleIds(episodic)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
        assertThat(failedRuleIds(preference)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
    }

    @Test
    void rejectsOutOfRangeConfidence() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, "k", 1.2, false), session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
    }

    @Test
    void rejectsTemporaryCandidate() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.USER_EXPLICIT, "k", 0.95, true), session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.NOT_TEMPORARY);
    }

    @Test
    void rejectsBlankContent() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .memoryKey("k").value(" ").summary(null)
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.NO_CHITCHAT);
    }

    @Test
    void rejectsProjectScopeUntilSupported() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.PROJECT).ownerKey("conv-1")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.SCOPE_ALLOWED);
        assertThat(decision.getRuleResults().stream()
                .filter(r -> AdmissionRuleIds.SCOPE_ALLOWED.equals(r.getRuleId()))
                .findFirst().orElseThrow().getReason()).contains("PROJECT");
    }

    @Test
    void conversationScopeRequiresMatchingOwner() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("other-conv")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.SCOPE_ALLOWED);
    }

    @Test
    void globalSemanticRequiresTrustedSource() {
        var weak = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.GLOBAL).ownerKey("global")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.REPORT_ARTIFACT)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();
        var strong = MemoryCandidate.builder()
                .candidateId("cand-2").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.GLOBAL).ownerKey("global")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        assertThat(failedRuleIds(service.evaluate(weak, session())))
                .contains(AdmissionRuleIds.SCOPE_ALLOWED);
        assertThat(service.evaluate(strong, session()).isAccepted()).isTrue();
    }

    @Test
    void globalPreferenceOnlyForExplicitUser() {
        var explicit = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL).ownerKey("user-1")
                .memoryKey("report.language").value("中文").summary("报告默认中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        assertThat(service.evaluate(explicit, session()).isAccepted()).isTrue();
    }

    @Test
    void nullCandidateIsRejected() {
        var decision = service.evaluate(null, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(decision.getOutcome()).isEqualTo(AdmissionOutcome.REJECT);
        assertThat(decision.getRuleResults()).isEmpty();
    }

    @Test
    void allRulesRunEvenWhenEarlierFail() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .memoryKey(null).value("值").summary("摘要")
                .confidence(0.2).source(MemorySource.MODEL_INFERENCE)
                .evidence(List.of()).temporary(true).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.getRuleResults()).hasSize(AdmissionRuleIds.ALL.size());
        assertThat(decision.getRuleResults()).extracting(AdmissionDecision.RuleResult::getRuleId)
                .containsExactlyElementsOf(AdmissionRuleIds.ALL);
        assertThat(decision.isAccepted()).isFalse();
    }
}
