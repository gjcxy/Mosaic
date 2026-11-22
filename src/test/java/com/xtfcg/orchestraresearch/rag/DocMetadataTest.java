package com.xtfcg.orchestraresearch.rag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DocMetadataTest {

    @Test
    void validLowercaseTagsPass() {
        assertThat(new DocMetadata("ai_industry", "report").isValid()).isTrue();
        assertThat(new DocMetadata("general", "upload").isValid()).isTrue();
    }

    @Test
    void blankOrUppercaseTagsAreInvalid() {
        assertThat(new DocMetadata("", "report").isValid()).isFalse();
        assertThat(new DocMetadata("ai_industry", "").isValid()).isFalse();
        assertThat(new DocMetadata("AI_industry", "report").isValid()).isFalse();
        assertThat(new DocMetadata("ai industry", "report").isValid()).isFalse();
    }

    @Test
    void ofOrDefaultFillsBlankFieldsIndividually() {
        assertThat(DocMetadata.ofOrDefault(null, null))
                .isEqualTo(new DocMetadata("general", "upload"));
        assertThat(DocMetadata.ofOrDefault("ai_industry", " "))
                .isEqualTo(new DocMetadata("ai_industry", "upload"));
    }

    @Test
    void nullFieldsBecomeEmptyStrings() {
        assertThat(new DocMetadata(null, null)).isEqualTo(new DocMetadata("", ""));
    }
}
