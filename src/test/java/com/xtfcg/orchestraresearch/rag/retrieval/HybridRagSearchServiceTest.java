package com.xtfcg.orchestraresearch.rag.retrieval;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.SourceType;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HybridRagSearchService 单元测试（mock HybridRetriever）：
 * 输出格式（"[文档] " + 标题 + 换行 + 内容）、空结果透传与生产过滤配置。
 */
class HybridRagSearchServiceTest {

    private HybridRetriever hybridRetriever;
    private RagProperties ragProperties;
    private HybridRagSearchService service;

    @BeforeEach
    void setUp() {
        hybridRetriever = mock(HybridRetriever.class);
        ragProperties = new RagProperties();
        service = new HybridRagSearchService(hybridRetriever, ragProperties);
    }

    @Test
    void searchFormatsHitsAsDocumentText() {
        when(hybridRetriever.retrieveWithRewrite(eq("查询"), eq(3), eq(SearchFilter.none()), eq(false)))
                .thenReturn(List.of(new HybridRetriever.RetrievalHit("来源.docx", "hash-1", 0, "内容块", 0.5)));

        var results = service.search("查询", 3);

        assertThat(results).containsExactly("[文档] 来源.docx\n内容块");
        verify(hybridRetriever).retrieveWithRewrite(eq("查询"), eq(3), eq(SearchFilter.none()), eq(false));
    }

    @Test
    void searchFormatsHeadingWhenPresent() {
        when(hybridRetriever.retrieveWithRewrite(eq("查询"), eq(3), eq(SearchFilter.none()), eq(false)))
                .thenReturn(List.of(new HybridRetriever.RetrievalHit("来源.docx", "hash-1", 0, "## 节", "内容块", 0.5)));

        var results = service.search("查询", 3);

        assertThat(results).containsExactly("[文档] 来源.docx\n[章节] ## 节\n内容块");
    }

    @Test
    void searchPassesEmptyThrough() {
        when(hybridRetriever.retrieveWithRewrite(eq("查询"), eq(3), eq(SearchFilter.none()), eq(false)))
                .thenReturn(List.of());

        assertThat(service.search("查询", 3)).isEmpty();
    }

    @Test
    void searchUsesConfiguredProductionFilter() {
        ragProperties.getRetrieval().setDomain("ai_industry");
        ragProperties.getRetrieval().setDocType("report");
        var filter = new SearchFilter("ai_industry", "report");
        when(hybridRetriever.retrieveWithRewrite("查询", 3, filter, false)).thenReturn(List.of());

        service.search("查询", 3);

        verify(hybridRetriever).retrieveWithRewrite("查询", 3, filter, false);
    }
}
