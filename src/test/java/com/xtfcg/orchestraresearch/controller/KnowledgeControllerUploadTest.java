package com.xtfcg.orchestraresearch.controller;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.ingest.ImportTaskResult;
import com.xtfcg.orchestraresearch.rag.ingest.ImportTaskStatus;
import com.xtfcg.orchestraresearch.rag.ingest.KnowledgeImportService;
import com.xtfcg.orchestraresearch.rag.retrieval.EsRagSearchService;
import com.xtfcg.orchestraresearch.rag.retrieval.HybridRetriever;
import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * /knowledge/upload 标签参数校验：合法标签透传，非法标签 400。
 */
class KnowledgeControllerUploadTest {

    private final KnowledgeImportService importService = mock(KnowledgeImportService.class);
    private final KnowledgeController controller = new KnowledgeController(
            importService, mock(RagSearchService.class), mock(HybridRetriever.class),
            mock(PgVectorRepository.class), mock(EsRagSearchService.class),
            mock(EmbeddingService.class), new RagProperties());

    @Test
    void uploadPassesValidatedMetadata() throws Exception {
        var file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("a.md");
        when(file.getBytes()).thenReturn("内容".getBytes(StandardCharsets.UTF_8));
        when(importService.submit(anyString(), any(byte[].class), eq(SourceType.UPLOAD),
                any(DocMetadata.class))).thenReturn(new ImportTaskResult(
                "t", "a.md", "h", SourceType.UPLOAD, ImportTaskStatus.PENDING,
                0, 0, 0, null, 0, false));

        var response = controller.upload(file, "ai_industry", "report");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(importService).submit(eq("a.md"), any(byte[].class), eq(SourceType.UPLOAD),
                eq(new DocMetadata("ai_industry", "report")));
    }

    @Test
    void uploadRejectsInvalidMetadata() {
        var file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("a.md");

        var response = controller.upload(file, "AI Industry", "report");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(importService, never()).submit(anyString(), any(byte[].class), any(), any());
    }
}
