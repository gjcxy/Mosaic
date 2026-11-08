package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecallRankerTest {

    private static RecallHit hit(long id, double score, double confidence, long updatedAt) {
        return RecallHit.builder()
                .id(id).score(score).confidence(confidence).updatedAt(updatedAt)
                .value("v" + id).build();
    }

    @Test
    void sortsByScoreThenConfidenceThenUpdatedAtThenId() {
        var ranked = RecallRanker.rank(List.of(
                hit(1, 0.8, 0.5, 10),
                hit(2, 0.9, 0.5, 10),
                hit(3, 0.8, 0.9, 10),
                hit(4, 0.8, 0.5, 20),
                hit(5, 0.8, 0.5, 10)), 10);

        assertThat(ranked).extracting(RecallHit::getId)
                .containsExactly(2L, 3L, 4L, 5L, 1L);
    }

    @Test
    void limitCutsFromTheEnd() {
        var ranked = RecallRanker.rank(List.of(
                hit(1, 0.9, 0.9, 10),
                hit(2, 0.8, 0.9, 10),
                hit(3, 0.7, 0.9, 10)), 2);

        assertThat(ranked).extracting(RecallHit::getId).containsExactly(1L, 2L);
    }

    @Test
    void emptyInputReturnsEmpty() {
        assertThat(RecallRanker.rank(null, 5)).isEmpty();
        assertThat(RecallRanker.rank(List.of(), 5)).isEmpty();
    }
}
