package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultPromotionServiceTest {

    private MemoryCandidateExtractor extractor;
    private AdmissionService admissionService;
    private PromotionProperties props;
    private DefaultPromotionService service;

    @BeforeEach
    void setUp() {
        extractor = mock(MemoryCandidateExtractor.class);
        admissionService = mock(AdmissionService.class);
        props = new PromotionProperties();
        service = new DefaultPromotionService(extractor, admissionService, props);
    }

    private static MemoryCandidate candidate(String id) {
        return MemoryCandidate.builder().candidateId(id).build();
    }

    private static AdmissionDecision decision(String candidateId, boolean accepted) {
        return AdmissionDecision.builder()
                .candidateId(candidateId)
                .accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .ruleResults(List.of())
                .reason("测试")
                .decidedAt(1L)
                .build();
    }

    @Test
    void promoteCombinesExtractionAndAdmission() {
        var first = candidate("c1");
        var second = candidate("c2");
        var session = SessionState.builder().conversationId("conv-1").build();
        when(extractor.extract(any(), any(), any())).thenReturn(List.of(first, second));
        when(admissionService.evaluate(first, session)).thenReturn(decision("c1", true));
        when(admissionService.evaluate(second, session)).thenReturn(decision("c2", false));

        var result = service.promote(TaskOutcome.builder().build(), TaskState.builder().build(), session);

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.acceptedCandidates()).containsExactly(first);
        assertThat(result.decisions()).extracting(AdmissionDecision::getCandidateId)
                .containsExactly("c1", "c2");
    }

    @Test
    void promoteReturnsEmptyWhenDisabled() {
        props.setEnabled(false);

        var result = service.promote(TaskOutcome.builder().build(), TaskState.builder().build(),
                SessionState.builder().build());

        assertThat(result.getItems()).isEmpty();
        assertThat(result.acceptedCandidates()).isEmpty();
        verifyNoInteractions(extractor, admissionService);
    }

    @Test
    void promotePassesSessionToAdmission() {
        var candidate = candidate("c1");
        var session = SessionState.builder().conversationId("conv-1").build();
        when(extractor.extract(any(), any(), any())).thenReturn(List.of(candidate));
        when(admissionService.evaluate(candidate, session)).thenReturn(decision("c1", true));

        service.promote(TaskOutcome.builder().build(), TaskState.builder().build(), session);

        verify(admissionService).evaluate(candidate, session);
    }

    @Test
    void promoteSkipsNullCandidates() {
        when(extractor.extract(any(), any(), any()))
                .thenReturn(java.util.Arrays.asList(null, candidate("c1")));
        when(admissionService.evaluate(any(), any())).thenReturn(decision("c1", true));

        var result = service.promote(TaskOutcome.builder().build(), TaskState.builder().build(),
                SessionState.builder().build());

        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getCandidate().getCandidateId()).isEqualTo("c1");
    }
}
