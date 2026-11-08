package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecallBudgetTrimmerTest {

    private static RecallHit hit(long id, String value) {
        return RecallHit.builder().id(id).value(value).build();
    }

    @Test
    void keepsAllWhenWithinBudget() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc"), hit(2, "def")), 10);

        assertThat(result.hits()).hasSize(2);
        assertThat(result.omitted()).isFalse();
    }

    @Test
    void truncatesLastAndMarksOmitted() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc"), hit(2, "defgh")), 5);

        assertThat(result.hits()).hasSize(2);
        assertThat(result.hits().get(0).getValue()).isEqualTo("abc");
        assertThat(result.hits().get(1).getValue()).isEqualTo("de");
        assertThat(result.omitted()).isTrue();
    }

    @Test
    void budgetExhaustedDropsRemainingHits() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc"), hit(2, "def")), 3);

        assertThat(result.hits()).extracting(RecallHit::getId).containsExactly(1L);
        assertThat(result.omitted()).isTrue();
    }

    @Test
    void nonPositiveBudgetIsTreatedAsOneChar() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc")), 0);

        assertThat(result.hits()).hasSize(1);
        assertThat(result.hits().get(0).getValue()).isEqualTo("a");
        assertThat(result.omitted()).isTrue();
    }

    @Test
    void emptyInputReturnsEmpty() {
        var result = RecallBudgetTrimmer.trim(List.of(), 10);

        assertThat(result.hits()).isEmpty();
        assertThat(result.omitted()).isFalse();
    }
}
