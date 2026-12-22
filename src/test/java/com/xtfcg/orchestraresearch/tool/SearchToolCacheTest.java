package com.xtfcg.orchestraresearch.tool;

import com.alibaba.cloud.ai.toolcalling.common.interfaces.SearchService;
import com.alibaba.cloud.ai.toolcalling.tavily.TavilySearchService;
import com.xtfcg.orchestraresearch.cache.CacheDomain;
import com.xtfcg.orchestraresearch.cache.CacheKeys;
import com.xtfcg.orchestraresearch.cache.CacheProperties;
import com.xtfcg.orchestraresearch.cache.CacheService;
import com.xtfcg.orchestraresearch.observability.ExternalCallCounter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tavily 搜索缓存：按 effectiveQueries 命中，成功非空才写；失败/空结果/降级不写；关闭直通。
 */
class SearchToolCacheTest {

    private TavilySearchService tavily;
    private CacheService cacheService;
    private CacheKeys cacheKeys;
    private ExternalCallCounter externalCallCounter;
    private SearchTool tool;
    private Map<String, String> store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        tavily = mock(TavilySearchService.class);
        cacheService = mock(CacheService.class);
        var properties = new CacheProperties();
        properties.setEnabled(true);
        cacheKeys = new CacheKeys(properties);
        externalCallCounter = new ExternalCallCounter();
        store = new HashMap<>();

        tool = new SearchTool();
        ReflectionTestUtils.setField(tool, "tavilySearchService", tavily);
        ReflectionTestUtils.setField(tool, "cacheService", cacheService);
        ReflectionTestUtils.setField(tool, "cacheKeys", cacheKeys);
        ReflectionTestUtils.setField(tool, "externalCallCounter", externalCallCounter);

        when(cacheService.isEnabled(CacheDomain.SEARCH)).thenReturn(true);
        when(cacheService.get(eq(CacheDomain.SEARCH), anyString(),
                ArgumentMatchers.<Function<String, String>>any())).thenAnswer(invocation -> {
            var raw = store.get(invocation.getArgument(1, String.class));
            if (raw == null) {
                return null;
            }
            Function<String, String> parser = invocation.getArgument(2);
            try {
                return parser.apply(raw);
            } catch (RuntimeException e) {
                return null;
            }
        });
        doAnswer(invocation -> {
            store.put(invocation.getArgument(1, String.class), invocation.getArgument(2, String.class));
            return null;
        }).when(cacheService).put(eq(CacheDomain.SEARCH), anyString(), anyString());
    }

    private static SearchService.SearchContent content(String title, String content, String url) {
        return new SearchService.SearchContent(title, content, url, "");
    }

    private static SearchService.Response responseOf(SearchService.SearchContent... contents) {
        var response = mock(SearchService.Response.class);
        when(response.getSearchResult()).thenReturn(new SearchService.SearchResult(List.of(contents)));
        return response;
    }

    @Test
    void hitReturnsCachedTextWithoutCallingTavily() {
        var key = cacheKeys.search(List.of("q"), 5, 500);
        store.put(key, SearchTool.encodeCached("缓存结果"));

        var result = tool.searchWeb("q");

        assertThat(result).isEqualTo("缓存结果");
        verify(tavily, never()).query(anyString());
        assertThat(externalCallCounter.drain().tavilyQueries()).isZero();
    }

    @Test
    void missCachesSuccessfulResultAndSecondCallHits() {
        var response = responseOf(content("T1", "C1", "https://a"));
        when(tavily.query("q")).thenReturn(response);

        var first = tool.searchWeb("q");
        var second = tool.searchWeb("q");

        assertThat(first).contains("T1", "C1", "https://a");
        assertThat(second).isEqualTo(first);
        verify(tavily, times(1)).query("q");
        var key = cacheKeys.search(List.of("q"), 5, 500);
        assertThat(store).containsKey(key).containsValue(SearchTool.encodeCached(first));
        assertThat(externalCallCounter.drain().tavilyQueries()).isEqualTo(1);
    }

    @Test
    void differentQueryMissesCache() {
        var responseA = responseOf(content("TA", "CA", "https://a"));
        var responseB = responseOf(content("TB", "CB", "https://b"));
        when(tavily.query("a")).thenReturn(responseA);
        when(tavily.query("b")).thenReturn(responseB);

        assertThat(tool.searchWeb("a")).contains("TA");
        assertThat(tool.searchWeb("b")).contains("TB");

        verify(tavily).query("a");
        verify(tavily).query("b");
        assertThat(store).hasSize(2);
    }

    @Test
    void failuresAndEmptyResultsAreNotCached() {
        var emptyResponse = responseOf();
        when(tavily.query("fail")).thenThrow(new RuntimeException("tavily down"));
        when(tavily.query("empty")).thenReturn(emptyResponse);

        assertThat(tool.searchWeb("fail")).contains("网络搜索失败");
        assertThat(tool.searchWeb("empty")).contains("未搜索到任何结果");

        assertThat(store).isEmpty();
        verify(cacheService, never()).put(eq(CacheDomain.SEARCH), anyString(), anyString());
    }

    @Test
    void partialSubQueryFailureIsNotCached() {
        var partialResponse = responseOf(content("T9", "C9", "https://9"));
        when(tavily.query("w1 w2 w3 w4 w5")).thenThrow(new RuntimeException("timeout"));
        when(tavily.query("w6 w7 w8 w9")).thenReturn(partialResponse);

        var result = tool.searchWeb("w1 w2 w3 w4 w5 w6 w7 w8 w9");

        assertThat(result).contains("T9");
        assertThat(store).isEmpty();
        verify(cacheService, never()).put(eq(CacheDomain.SEARCH), anyString(), anyString());
    }

    @Test
    void disabledCacheSkipsReadsAndWrites() {
        var response = responseOf(content("T1", "C1", "https://a"));
        when(cacheService.isEnabled(CacheDomain.SEARCH)).thenReturn(false);
        when(tavily.query("q")).thenReturn(response);

        assertThat(tool.searchWeb("q")).contains("T1");
        verify(cacheService, never()).get(any(), anyString(), any());
        verify(cacheService, never()).put(any(), anyString(), anyString());
    }

    @Test
    void encodeDecodeRoundTripAndInvalidPayload() {
        var encoded = SearchTool.encodeCached("结果文本");

        assertThat(SearchTool.decodeCached(encoded)).isEqualTo("结果文本");
        assertThatThrownBy(() -> SearchTool.decodeCached("{\"schema\":2,\"text\":\"x\"}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SearchTool.decodeCached("{\"schema\":1}"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
