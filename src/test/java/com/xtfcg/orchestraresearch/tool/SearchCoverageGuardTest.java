package com.xtfcg.orchestraresearch.tool;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchCoverageGuardTest {

    @Test
    void exactDuplicateIsRejected() {
        var guard = new SearchCoverageGuard();

        assertThat(guard.check("2025 AI 芯片 供给")).isEmpty();
        var rejection = guard.check("2025 AI 芯片 供给");

        assertThat(rejection).isPresent();
        assertThat(rejection.get().similarity()).isEqualTo(1.0);
        assertThat(rejection.get().matchedQuery()).isEqualTo("2025 AI 芯片 供给");
        assertThat(guard.coveredQueries()).containsExactly("2025 AI 芯片 供给");
    }

    @Test
    void reorderedKeywordsAreRejected() {
        var guard = new SearchCoverageGuard();
        guard.check("AI 教育 落地 案例");

        var rejection = guard.check("案例 AI 教育 落地");

        assertThat(rejection).isPresent();
        assertThat(rejection.get().similarity()).isEqualTo(1.0);
    }

    @Test
    void spacingVariantIsRejected() {
        var guard = new SearchCoverageGuard();
        guard.check("全球AI融资总额");

        var rejection = guard.check("全球 AI 融资 总额");

        assertThat(rejection).isPresent();
        assertThat(rejection.get().similarity()).isEqualTo(1.0);
    }

    @Test
    void mediaNameDifferenceIsRejected() {
        var guard = new SearchCoverageGuard();
        guard.check("36氪 AI芯片供给");

        var rejection = guard.check("AI芯片供给");

        assertThat(rejection).isPresent();
        assertThat(rejection.get().similarity()).isEqualTo(1.0);
    }

    @Test
    void partialDuplicateAfterSplittingIsRejected() {
        var guard = new SearchCoverageGuard();
        guard.check("w1 w2 w3 w4 w5 w6 w7 w8 w9");

        var rejection = guard.check("w1 w2 w3 w4 w5");

        assertThat(rejection).isPresent();
        assertThat(rejection.get().similarity()).isEqualTo(1.0);
    }

    @Test
    void differentDirectionIsAllowed() {
        var guard = new SearchCoverageGuard();

        assertThat(guard.check("2026 中国 AI 产业规模")).isEmpty();
        assertThat(guard.check("AI 芯片 供给 格局")).isEmpty();
        assertThat(guard.coveredQueries()).hasSize(2);
    }

    @Test
    void blankQueryIsAllowedAndNotRecorded() {
        var guard = new SearchCoverageGuard();

        assertThat(guard.check(null)).isEmpty();
        assertThat(guard.check("   ")).isEmpty();
        assertThat(guard.coveredQueries()).isEmpty();
    }

    @Test
    void consecutiveRejectionsResetAfterNewDirection() {
        var guard = new SearchCoverageGuard();
        guard.check("AI 芯片 供给");

        assertThat(guard.check("AI 芯片 供给")).isPresent();
        assertThat(guard.check("AI 芯片 供给")).isPresent();
        assertThat(guard.check("AI 芯片 供给")).isPresent();
        assertThat(guard.consecutiveRejections()).isEqualTo(3);

        assertThat(guard.check("AI 教育 落地 案例")).isEmpty();
        assertThat(guard.consecutiveRejections()).isZero();
    }
}
