package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DefaultMemoryEmbeddingPortTest {

    @Test
    void delegatesToEmbeddingService() {
        var embeddingService = mock(EmbeddingService.class);
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f, 0.2f}));
        var port = new DefaultMemoryEmbeddingPort(embeddingService);

        assertThat(port.embed("文本")).containsExactly(0.1f, 0.2f);
    }

    @Test
    void emptyResultIsFailure() {
        var embeddingService = mock(EmbeddingService.class);
        when(embeddingService.embed(anyList())).thenReturn(List.of());
        var port = new DefaultMemoryEmbeddingPort(embeddingService);

        assertThatThrownBy(() -> port.embed("文本")).isInstanceOf(IllegalStateException.class);
    }
}
