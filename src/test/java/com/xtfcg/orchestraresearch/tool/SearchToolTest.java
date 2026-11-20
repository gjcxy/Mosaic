package com.xtfcg.orchestraresearch.tool;

import com.alibaba.cloud.ai.toolcalling.common.interfaces.SearchService;
import com.alibaba.cloud.ai.toolcalling.tavily.TavilySearchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SearchTool 结果上限：单次最多返回 max-results 条，单条 content 截到 content-bytes；
 * 超长/媒体堆词 query 按规则拆分后逐条检索并合并。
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
    void splitsLongQueryAndCapsMergedResults() {
        var tavily = mock(TavilySearchService.class);
        var first = "w1 w2 w3 w4 w5 w6 w7 w8";
        var second = "w9 w10 w11 w12 w13 w14 w15 w16";
        var firstResponse = responseOf(content("t1", "u1"), content("t2", "u2"), content("t3", "u3"));
        var secondResponse = responseOf(content("t4", "u4"), content("t5", "u5"), content("t6", "u6"));
        when(tavily.query(first)).thenReturn(firstResponse);
        when(tavily.query(second)).thenReturn(secondResponse);

        var tool = new SearchTool();
        ReflectionTestUtils.setField(tool, "tavilySearchService", tavily);

        var output = tool.searchWeb(first + " " + second);

        verify(tavily).query(first);
        verify(tavily).query(second);
        assertThat(output).contains("生效查询2条", "最多展示5条", "已自动拆分");
        // 保持 P0-0 analyze_run.py 的原有日志格式可解析
        assertThat(output).containsPattern("共找到\\d+条结果（最多展示\\d+条）");
        assertThat(output).contains("t1", "t5").doesNotContain("t6");
        // 拆分后按轮转合并：每条子 query 的结果交替进入 top-5
        assertThat(output).containsSubsequence("t1", "t4", "t2");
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

    private static SearchService.SearchContent content(String title, String url) {
        return new SearchService.SearchContent(title, title + " content", url, "");
    }

    private static SearchService.Response responseOf(SearchService.SearchContent... contents) {
        var response = mock(SearchService.Response.class);
        when(response.getSearchResult()).thenReturn(new SearchService.SearchResult(List.of(contents)));
        return response;
    }
}
