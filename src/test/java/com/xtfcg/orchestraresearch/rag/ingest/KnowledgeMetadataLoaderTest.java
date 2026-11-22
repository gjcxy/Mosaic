package com.xtfcg.orchestraresearch.rag.ingest;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeMetadataLoaderTest {

    private static KnowledgeMetadataLoader loader(String yaml) {
        return new KnowledgeMetadataLoader(
                new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void defaultsAndFileOverridesAreResolvedByFileName() {
        var catalog = loader("""
                defaults:
                  domain: ai_industry
                  doc_type: report
                files:
                  a.docx:
                    domain: ai_agent
                    doc_type: paper
                """).load();

        assertThat(catalog.resolve("a.docx")).isEqualTo(new DocMetadata("ai_agent", "paper"));
        assertThat(catalog.resolve("b.md")).isEqualTo(new DocMetadata("ai_industry", "report"));
    }

    @Test
    void missingFileFallsBackToGeneralOther() {
        var catalog = new KnowledgeMetadataLoader(
                new ClassPathResource("knowledge-base/not-exist.yaml")).load();

        assertThat(catalog.resolve("a.md")).isEqualTo(DocMetadata.BUILTIN_FALLBACK);
    }

    @Test
    void invalidEntryFallsBackToDefaults() {
        var catalog = loader("""
                defaults:
                  domain: ai_industry
                  doc_type: report
                files:
                  bad.docx:
                    domain: "AI Industry"
                    doc_type: report
                """).load();

        assertThat(catalog.resolve("bad.docx")).isEqualTo(new DocMetadata("ai_industry", "report"));
        assertThat(catalog.resolve("ok.md")).isEqualTo(new DocMetadata("ai_industry", "report"));
    }

    @Test
    void invalidDefaultsFallBackToBuiltinFallback() {
        var catalog = loader("""
                defaults:
                  domain: ""
                  doc_type: report
                """).load();

        assertThat(catalog.resolve("a.md")).isEqualTo(DocMetadata.BUILTIN_FALLBACK);
    }
}
