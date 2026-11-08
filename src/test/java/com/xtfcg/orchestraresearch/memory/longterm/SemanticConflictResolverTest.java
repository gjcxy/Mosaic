package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.longterm.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticConflictResolverTest {

    private static MemoryRecord current(MemorySource source, double confidence, long validFrom) {
        return MemoryRecord.builder()
                .id(10L)
                .source(source)
                .confidence(confidence)
                .validFrom(validFrom)
                .value("当前值")
                .build();
    }

    private static MemoryCandidate candidate(MemorySource source, double confidence, long observedAt) {
        return MemoryCandidate.builder()
                .source(source)
                .confidence(confidence)
                .observedAt(observedAt)
                .value("候选值")
                .build();
    }

    @Test
    void higherSourceRankWins() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.REPORT_ARTIFACT, 0.99, 9_999L),
                candidate(MemorySource.VERIFIED_TOOL, 0.5, 1L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).contains("来源可信度更高");
    }

    @Test
    void lowerSourceRankLoses() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.5, 1L),
                candidate(MemorySource.REPORT_ARTIFACT, 0.99, 9_999L));

        assertThat(result.candidateWins()).isFalse();
        assertThat(result.reason()).contains("来源可信度低于当前值");
    }

    @Test
    void sameSourceHigherConfidenceWins() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.6, 9_999L),
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 1L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).contains("置信度更高");
    }

    @Test
    void sameSourceSameConfidenceNewerObservationWins() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.9, 100L),
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 200L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).contains("观察时间更新");
    }

    @Test
    void fullTieKeepsCurrent() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.9, 100L),
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 100L));

        assertThat(result.candidateWins()).isFalse();
        assertThat(result.reason()).contains("保留当前值");
    }
}
