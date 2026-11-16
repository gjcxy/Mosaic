package com.xtfcg.orchestraresearch.tool;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 知识库检索工具
 * <p>
 * 供研究员智能体在 ReAct 循环中调用，检索本地知识库（内部委托 {@link RagSearchService}）。
 * 与网络搜索（{@link SearchTool}）互补：网络搜索获取外部信息，知识库检索获取内部沉淀内容。
 */
@Slf4j
@Component
public class RagTool {

    @Resource
    private RagSearchService ragSearchService;
    // topK 硬上限：防止模型传入过大值把知识库全文塞进上下文
    @Value("${xtfcg.ai.tools.rag.max-top-k:5}")
    private int maxTopK = 5;

    /**
     * 知识库检索：检索本地知识库中与关键词相关的文档片段（标题、内容）
     *
     * @param query 检索关键词
     * @param topK  返回条数，建议 1-5
     * @return 格式化的知识库检索结果文本
     */
    @Tool(description = "检索本地知识库，返回与关键词相关的文档片段（标题+内容），用于补充内部知识")
    public String searchKnowledgeBase(@ToolParam(description = "检索关键词，应具体且包含主题核心要素") String query,
                                      @ToolParam(description = "返回条数，建议1-5") Integer topK) {
        var top = topK == null || topK <= 0 ? 3 : Math.min(topK, Math.max(1, this.maxTopK));
        log.info("📚 知识库检索 query={} topK={}", query, top);
        var docs = ragSearchService.search(query, top);
        log.info("📚 知识库检索完成 query={} 命中{}条", query, docs.size());
        if (docs.isEmpty()) {
            return "知识库中未检索到相关内容，可考虑使用网络搜索获取信息。";
        }
        var sb = new StringBuilder();
        sb.append(StrUtil.format("知识库检索[{}]命中{}条结果:\n", query, docs.size()));
        int index = 1;
        for (var doc : docs) {
            sb.append(index++).append(". ").append(StrUtil.truncateUtf8(doc, 800)).append('\n');
        }
        return sb.toString();
    }
}
