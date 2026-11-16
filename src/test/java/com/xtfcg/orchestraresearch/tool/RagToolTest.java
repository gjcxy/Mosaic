package com.xtfcg.orchestraresearch.tool;

import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RagTool 结果上限：topK 超过硬上限时按上限检索。
 */
class RagToolTest {

    @Test
    void capsTopK() {
        var service = mock(RagSearchService.class);
        when(service.search("q", 5)).thenReturn(List.of("d1", "d2", "d3", "d4", "d5"));
        var tool = new RagTool();
        ReflectionTestUtils.setField(tool, "ragSearchService", service);

        var output = tool.searchKnowledgeBase("q", 20);

        verify(service).search("q", 5);
        assertThat(output).contains("命中5条结果");
    }
}
