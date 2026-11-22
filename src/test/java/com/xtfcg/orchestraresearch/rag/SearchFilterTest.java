package com.xtfcg.orchestraresearch.rag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchFilterTest {

    @Test
    void noneHasNoDimensions() {
        var filter = SearchFilter.none();
        assertThat(filter.hasDomain()).isFalse();
        assertThat(filter.hasDocType()).isFalse();
    }

    @Test
    void blankValuesAreTreatedAsAbsent() {
        var filter = new SearchFilter(" ", null);
        assertThat(filter.hasDomain()).isFalse();
        assertThat(filter.hasDocType()).isFalse();
    }

    @Test
    void providedValuesAreExposed() {
        var filter = new SearchFilter("ai_industry", "report");
        assertThat(filter.hasDomain()).isTrue();
        assertThat(filter.hasDocType()).isTrue();
        assertThat(filter.domain()).isEqualTo("ai_industry");
        assertThat(filter.docType()).isEqualTo("report");
    }
}
