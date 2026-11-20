package com.xtfcg.orchestraresearch.rag.retrieval;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 融合后精排：调用 DashScope rerank API 对候选文档重新排序。
 * <p>
 * 失败（HTTP 错误、超时、响应非法、下标越界）统一抛 {@link RerankException}，
 * 由调用方回退 RRF 顺序，不影响检索主链路。
 */
@Slf4j
@Component
public class RerankService {

    private final RagProperties ragProperties;

    public RerankService(RagProperties ragProperties) {
        this.ragProperties = ragProperties;
    }

    /**
     * 开关与 Key 同时就绪才启用；缺 Key 时静默降级，避免每次检索都打外部请求。
     */
    public boolean isEnabled() {
        var rerank = ragProperties.getHybrid().getRerank();
        return rerank.isEnabled() && StrUtil.isNotBlank(rerank.getApiKey());
    }

    /**
     * 对候选文档精排，返回按相关度降序的候选下标（同分按下标升序，保证确定性）。
     */
    public List<Integer> rank(String query, List<String> documents) {
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        var rerank = ragProperties.getHybrid().getRerank();
        var body = Map.of(
                "model", rerank.getModel(),
                "input", Map.of("query", StrUtil.nullToEmpty(query), "documents", documents),
                "parameters", Map.of("return_documents", false, "top_n", documents.size()));
        try {
            var response = HttpRequest.post(rerank.getBaseUrl())
                    .header("Authorization", "Bearer " + rerank.getApiKey())
                    .header("Content-Type", "application/json")
                    .timeout(Math.max(1, rerank.getTimeoutMs()))
                    .body(JSONUtil.toJsonStr(body))
                    .execute();
            if (response.getStatus() >= 400) {
                throw new RerankException(StrUtil.format("rerank API 返回 HTTP {}：{}",
                        response.getStatus(), StrUtil.truncateUtf8(
                                StrUtil.nullToEmpty(response.body()), 300)));
            }
            return parseResults(response.body(), documents.size());
        } catch (RerankException e) {
            throw e;
        } catch (Exception e) {
            throw new RerankException("rerank 请求失败：" + e.getMessage(), e);
        }
    }

    /**
     * 解析 DashScope 响应：output.results[{index, relevance_score}] → 下标降序列表。
     * 包内可见便于单元测试。
     */
    static List<Integer> parseResults(String body, int expectedSize) {
        JSONObject obj;
        try {
            obj = JSONUtil.parseObj(body);
        } catch (RuntimeException e) {
            throw new RerankException("rerank 响应不是合法 JSON");
        }
        var output = obj.getJSONObject("output");
        var results = output == null ? null : output.getJSONArray("results");
        if (results == null || results.isEmpty()) {
            throw new RerankException("rerank 响应缺少 output.results");
        }
        var scored = new ArrayList<ScoredIndex>(results.size());
        for (var item : results) {
            if (!(item instanceof JSONObject result)) {
                throw new RerankException("rerank 结果元素格式错误");
            }
            var index = result.getInt("index");
            var score = result.getDouble("relevance_score");
            if (index == null || score == null || index < 0 || index >= expectedSize) {
                throw new RerankException("rerank 结果下标非法：index=" + index
                        + "，候选数=" + expectedSize);
            }
            scored.add(new ScoredIndex(index, score));
        }
        scored.sort(Comparator.comparingDouble(ScoredIndex::score).reversed()
                .thenComparingInt(ScoredIndex::index));
        return scored.stream().map(ScoredIndex::index).toList();
    }

    private record ScoredIndex(int index, double score) {
    }
}
