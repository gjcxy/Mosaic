package com.xtfcg.orchestraresearch.observability;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 外部调用计数：RAG/Tavily/Embedding 分别累计，drain 后清零。
 */
class ExternalCallCounterTest {

    @Test
    void accumulatesAndDrainsExternalCalls() {
        var counter = new ExternalCallCounter();
        counter.ragSearch();
        counter.tavilyQuery();
        counter.tavilyQuery();
        counter.embedding(3);
        counter.embedding(2);

        var calls = counter.drain();

        assertThat(calls.ragSearches()).isEqualTo(1);
        assertThat(calls.tavilyQueries()).isEqualTo(2);
        assertThat(calls.embeddingCalls()).isEqualTo(2);
        assertThat(calls.embeddingTexts()).isEqualTo(5);
        assertThat(calls.summary()).contains("ragSearch=1")
                .contains("tavilyQuery=2")
                .contains("embeddingCall=2")
                .contains("embeddingTexts=5");
        assertThat(counter.drain().summary())
                .contains("ragSearch=0", "tavilyQuery=0", "embeddingCall=0", "embeddingTexts=0");
    }

    @Test
    void nonPositiveEmbeddingTextCountStillCountsCall() {
        var counter = new ExternalCallCounter();
        counter.embedding(0);

        var calls = counter.drain();

        assertThat(calls.embeddingCalls()).isEqualTo(1);
        assertThat(calls.embeddingTexts()).isZero();
    }
}
