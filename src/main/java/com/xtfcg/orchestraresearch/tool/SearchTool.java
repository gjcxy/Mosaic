package com.xtfcg.orchestraresearch.tool;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.alibaba.cloud.ai.toolcalling.tavily.TavilySearchService;
import com.xtfcg.orchestraresearch.cache.CacheDomain;
import com.xtfcg.orchestraresearch.cache.CacheKeys;
import com.xtfcg.orchestraresearch.cache.CacheService;
import com.xtfcg.orchestraresearch.observability.ExternalCallCounter;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 网络搜索工具
 * <p>
 * 基于 Tavily 搜索引擎（spring-ai-alibaba-starter-tool-calling-tavilysearch），
 * 供研究员智能体在 ReAct 循环中调用。返回结果为结构化文本（标题、内容、URL），
 * 便于模型直接引用来源。调用前按 {@link SearchQueryRules} 拆分超长/媒体堆词 query，
 * 逐条检索后按 URL 去重合并，总展示条数仍受 max-results 约束。
 */
@Slf4j
@Component
public class SearchTool {

    @Resource
    private TavilySearchService tavilySearchService;
    @Resource
    private ExternalCallCounter externalCallCounter;
    @Resource
    private CacheService cacheService;
    @Resource
    private CacheKeys cacheKeys;
    // 单次查询最多返回条数：防止一次搜索把太多结果塞进 ReAct 历史
    @Value("${xtfcg.ai.tools.search.max-results:5}")
    private int maxResults = 5;
    // 单条结果正文的字节上限（与 StrUtil.truncateUtf8 语义一致）
    @Value("${xtfcg.ai.tools.search.content-bytes:500}")
    private int contentBytes = 500;

    /**
     * 网络搜索：使用 Tavily 搜索引擎检索关键词，返回搜索结果列表（标题、内容摘要、来源URL）
     *
     * @param query 搜索关键词
     * @return 格式化的搜索结果文本
     */
    @Tool(description = "使用搜索引擎检索关键词，返回搜索结果列表（标题、摘要、来源URL），用于网络信息采集")
    public String searchWeb(@ToolParam(description = "搜索关键词，应具体且包含主题核心要素") String query) {
        var queries = SearchQueryRules.effectiveQueries(query);
        if (queries.isEmpty()) {
            return "未搜索到任何结果，请尝试更换关键词或使用同义词。";
        }
        log.info("网络搜索 query 规则：原始[{}] → 生效{}条{}", query, queries.size(), queries);
        int limit = Math.max(1, this.maxResults);
        int contentLimit = Math.max(1, this.contentBytes);
        boolean cacheEnabled = cacheService != null && cacheKeys != null
                && cacheService.isEnabled(CacheDomain.SEARCH);
        String cacheKey = null;
        if (cacheEnabled) {
            cacheKey = cacheKeys.search(queries, limit, contentLimit);
            var cached = cacheService.get(CacheDomain.SEARCH, cacheKey, SearchTool::decodeCached);
            if (cached != null) {
                log.info("网络搜索命中缓存 query={} 生效{}条", query, queries.size());
                return cached;
            }
        }

        var perQueryContents = new ArrayList<List<SearchContentView>>();
        int nullResponses = 0;
        String lastError = null;
        for (var effective : queries) {
            var hits = new ArrayList<SearchContentView>();
            if (externalCallCounter != null) {
                externalCallCounter.tavilyQuery();
            }
            try {
                var response = tavilySearchService.query(effective);
                if (response == null) {
                    nullResponses++;
                    continue;
                }
                var searchResult = response.getSearchResult();
                if (searchResult == null || searchResult.results() == null || searchResult.results().isEmpty()) {
                    continue;
                }
                for (var content : searchResult.results()) {
                    hits.add(new SearchContentView(
                            StrUtil.nullToEmpty(content.title()),
                            StrUtil.nullToEmpty(content.content()),
                            StrUtil.nullToEmpty(content.url())));
                }
            } catch (Exception e) {
                log.error("网络搜索失败，query:{}", effective, e);
                lastError = e.getMessage();
            } finally {
                perQueryContents.add(hits);
            }
        }
        // 轮转合并：每条子 query 的第 1 名、第 2 名…交替进入，避免首条子 query 独占 top-k
        var contents = new LinkedHashMap<String, SearchContentView>();
        int maxSize = perQueryContents.stream().mapToInt(List::size).max().orElse(0);
        for (int rank = 0; rank < maxSize; rank++) {
            for (var hits : perQueryContents) {
                if (rank < hits.size()) {
                    var hit = hits.get(rank);
                    contents.putIfAbsent(hit.key(), hit);
                }
            }
        }
        if (contents.isEmpty()) {
            if (lastError != null) {
                return StrUtil.format("网络搜索失败（{}），请稍后重试或更换关键词。", lastError);
            }
            return nullResponses > 0
                    ? "网络搜索无响应，请稍后重试或更换关键词。"
                    : "未搜索到任何结果，请尝试更换关键词或使用同义词。";
        }

        var sb = new StringBuilder();
        sb.append(StrUtil.format("搜索关键词[{}]共找到{}条结果（最多展示{}条）[生效查询{}条]:\n",
                query, contents.size(), limit, queries.size()));
        if (queries.size() > 1) {
            sb.append("（原始 query 超过 8 个关键词，已自动拆分为短 query；后续请直接提交 ≤8 词的 query）\n");
        }
        int index = 1;
        for (var content : contents.values().stream().limit(limit).toList()) {
            sb.append(index++).append(". ").append(content.title()).append('\n')
                    .append("   内容: ").append(StrUtil.truncateUtf8(
                            content.content(), contentLimit)).append('\n')
                    .append("   来源: ").append(content.url()).append('\n');
        }
        var output = sb.toString();
        // 部分子查询失败/无响应属于降级结果，不写缓存
        if (cacheEnabled && lastError == null && nullResponses == 0) {
            cacheService.put(CacheDomain.SEARCH, cacheKey, encodeCached(output));
        }
        return output;
    }

    static String encodeCached(String text) {
        return JSONUtil.createObj()
                .set("schema", 1)
                .set("text", text)
                .toString();
    }

    static String decodeCached(String raw) {
        var obj = JSONUtil.parseObj(raw);
        if (obj.getInt("schema", -1) != 1) {
            throw new IllegalArgumentException("unsupported search cache schema");
        }
        var text = obj.getStr("text");
        if (text == null) {
            throw new IllegalArgumentException("search cache missing text");
        }
        return text;
    }

    /**
     * 合并后的单条结果（去重键为 URL，缺 URL 时用标题+内容）。
     */
    private record SearchContentView(String title, String content, String url) {

        private String key() {
            return StrUtil.isNotBlank(url) ? url : title + "|" + content;
        }
    }
}
