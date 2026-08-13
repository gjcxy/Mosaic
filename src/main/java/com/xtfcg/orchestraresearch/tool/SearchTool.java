package com.xtfcg.orchestraresearch.tool;

import cn.hutool.core.util.StrUtil;
import com.alibaba.cloud.ai.toolcalling.tavily.TavilySearchService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 网络搜索工具
 * <p>
 * 基于 Tavily 搜索引擎（spring-ai-alibaba-starter-tool-calling-tavilysearch），
 * 供研究员智能体在 ReAct 循环中调用。返回结果为结构化文本（标题、内容、URL），
 * 便于模型直接引用来源。
 */
@Slf4j
@Component
public class SearchTool {

    @Resource
    private TavilySearchService tavilySearchService;

    /**
     * 网络搜索：使用 Tavily 搜索引擎检索关键词，返回搜索结果列表（标题、内容摘要、来源URL）
     *
     * @param query 搜索关键词
     * @return 格式化的搜索结果文本
     */
    @Tool(description = "使用搜索引擎检索关键词，返回搜索结果列表（标题、摘要、来源URL），用于网络信息采集")
    public String searchWeb(@ToolParam(description = "搜索关键词，应具体且包含主题核心要素") String query) {
        try {
            var searchResult = tavilySearchService.query(query).getSearchResult();
            if (searchResult == null || searchResult.results() == null || searchResult.results().isEmpty()) {
                return "未搜索到任何结果，请尝试更换关键词或使用同义词。";
            }

            var sb = new StringBuilder();
            sb.append(StrUtil.format("搜索关键词[{}]共找到{}条结果:\n", query, searchResult.results().size()));
            int index = 1;
            for (var content : searchResult.results()) {
                sb.append(index++).append(". ").append(content.title()).append('\n')
                        .append("   内容: ").append(StrUtil.truncateUtf8(content.content(), 500)).append('\n')
                        .append("   来源: ").append(content.url()).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            log.error("网络搜索失败，query:{}", query, e);
            return StrUtil.format("网络搜索失败（{}），请稍后重试或更换关键词。", e.getMessage());
        }
    }
}
