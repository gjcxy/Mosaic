package com.xtfcg.orchestraresearch.tool;

import com.alibaba.cloud.ai.toolcalling.common.interfaces.SearchService;
import com.alibaba.cloud.ai.toolcalling.tavily.TavilySearchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SearchTool 结果上限：单次最多返回 max-results 条，单条 content 截到 content-bytes。
 */
class SearchToolTest {

    @Test
    void capsResultCountAndContentLength() {
        var tavily = mock(TavilySearchService.class);
        var response = mock(SearchService.Response.class);
        var contents = IntStream.rangeClosed(1, 8)
                .mapToObj(i -> new SearchService.SearchContent(
                        "title" + i, "content" + i + "x".repeat(1000), "url" + i, ""))
                .toList();
        when(response.getSearchResult()).thenReturn(new SearchService.SearchResult(contents));
        when(tavily.query("q")).thenReturn(response);

        var tool = new SearchTool();
        ReflectionTestUtils.setField(tool, "tavilySearchService", tavily);

        var output = tool.searchWeb("q");

        assertThat(output).contains("最多展示5条");
        assertThat(output).contains("title1", "title5");
        assertThat(output).doesNotContain("title6");
        // 单条 content 默认截到 500 字节，不应把 1000 个 x 全带出来
        assertThat(output).doesNotContain("x".repeat(600));
    }

    @Test
    void nullResponseReturnsFriendlyMessage() {
        var tavily = mock(TavilySearchService.class);
        when(tavily.query("q")).thenReturn(null);
        var tool = new SearchTool();
        ReflectionTestUtils.setField(tool, "tavilySearchService", tavily);

        var output = tool.searchWeb("q");

        assertThat(output).contains("网络搜索无响应");
    }
}
