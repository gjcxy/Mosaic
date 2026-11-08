package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallQuery;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultLongTermMemoryServiceRecallTest {

    private LongTermMemoryStore store;
    private MemoryEmbeddingPort embeddingPort;
    private LongTermMemoryProperties props;
    private DefaultLongTermMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        embeddingPort = mock(MemoryEmbeddingPort.class);
        props = new LongTermMemoryProperties();
        service = new DefaultLongTermMemoryService(store, embeddingPort, props);
        when(store.isAvailable()).thenReturn(true);
    }

    private static RecallHit hit(long id, double score, double confidence, long updatedAt, String value) {
        return RecallHit.builder()
                .type(MemoryType.SEMANTIC).id(id).memoryKey("k" + id)
                .value(value).score(score).confidence(confidence)
                .source(MemorySource.VERIFIED_TOOL).updatedAt(updatedAt)
                .build();
    }

    @Test
    void blankQueryOrDisabledReturnsEmptyWithoutEmbedding() {
        assertThat(service.recall(RecallQuery.builder().query(" ").build()).getHits()).isEmpty();
        props.setEnabled(false);
        assertThat(service.recall(RecallQuery.builder().query("任务").build()).getHits()).isEmpty();
        verifyNoInteractions(embeddingPort);
        verify(store, never()).recall(any(), any());
    }

    @Test
    void preferenceOnlyTypesReturnEmptyWithoutEmbedding() {
        var result = service.recall(RecallQuery.builder()
                .query("任务").types(List.of(MemoryType.PREFERENCE)).build());

        assertThat(result.getHits()).isEmpty();
        assertThat(result.isDegraded()).isFalse();
        verifyNoInteractions(embeddingPort);
    }

    @Test
    void appliesConfiguredDefaultsAndRankingAndTrimming() {
        when(embeddingPort.embed("任务")).thenReturn(new float[]{0.1f});
        when(store.recall(any(), any())).thenReturn(List.of(
                hit(1, 0.7, 0.9, 10, "abc"),
                hit(2, 0.9, 0.5, 10, "defgh")));

        var result = service.recall(RecallQuery.builder().query("任务").build());

        assertThat(result.getHits()).extracting(RecallHit::getId).containsExactly(2L, 1L);
        assertThat(result.isOmitted()).isFalse();
        assertThat(result.isDegraded()).isFalse();

        var captor = ArgumentCaptor.forClass(RecallQuery.class);
        verify(store).recall(any(), captor.capture());
        assertThat(captor.getValue().getTopK()).isEqualTo(5);
        assertThat(captor.getValue().getMinScore()).isEqualTo(0.55);
        assertThat(captor.getValue().getMaxChars()).isEqualTo(4000);
        assertThat(captor.getValue().getTypes())
                .containsExactly(MemoryType.SEMANTIC, MemoryType.EPISODIC);
    }

    @Test
    void omittedWhenBudgetTrimsContent() {
        when(embeddingPort.embed("任务")).thenReturn(new float[]{0.1f});
        when(store.recall(any(), any())).thenReturn(List.of(hit(1, 0.9, 0.9, 10, "abcdef")));

        var result = service.recall(RecallQuery.builder()
                .query("任务").maxChars(3).build());

        assertThat(result.getHits()).hasSize(1);
        assertThat(result.getHits().get(0).getValue()).isEqualTo("abc");
        assertThat(result.isOmitted()).isTrue();
    }

    @Test
    void storeUnavailableOrEmbeddingFailureIsDegraded() {
        when(store.isAvailable()).thenReturn(false);
        assertThat(service.recall(RecallQuery.builder().query("任务").build()).isDegraded()).isTrue();

        when(store.isAvailable()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenThrow(new IllegalStateException("embedding down"));
        assertThat(service.recall(RecallQuery.builder().query("任务").build()).isDegraded()).isTrue();
    }

    @Test
    void storeQueryFailureIsDegraded() {
        when(embeddingPort.embed("任务")).thenReturn(new float[]{0.1f});
        when(store.recall(any(), any())).thenThrow(new DataAccessResourceFailureException("db down"));

        var result = service.recall(RecallQuery.builder().query("任务").build());

        assertThat(result.getHits()).isEmpty();
        assertThat(result.isDegraded()).isTrue();
    }
}
