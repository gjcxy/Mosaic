package com.xtfcg.orchestraresearch.rag.retrieval;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 知识库检索 query 改写：轻量模型把用户问题扩展为原 query + 最多 2 条同义/子意图 query。
 * 异常、超时、空输出或解析失败时回退原 query，不阻断检索。
 */
@Slf4j
@Component
public class QueryRewriteService {

    static final String SYSTEM_PROMPT = """
            你是检索查询改写器。把用户问题改写成 1-3 条适合知识库检索的中文查询，
            覆盖同义词、上位词与子意图；保留关键实体，不要编造。
            只输出 JSON 字符串数组，例如 ["查询1","查询2"]，不要解释。每条不超过 60 字。""";

    private final RagProperties ragProperties;

    public QueryRewriteService(RagProperties ragProperties) {
        this.ragProperties = ragProperties;
    }

    /**
     * 开关与 Key 同时就绪才启用；缺 Key 时静默回退原 query。
     */
    public boolean isEnabled() {
        var rewrite = ragProperties.getRewrite();
        return rewrite.isEnabled() && StrUtil.isNotBlank(rewrite.getApiKey());
    }

    public List<String> rewrite(String query) {
        return rewrite(query, false);
    }

    /**
     * @param force true 时忽略 enabled 开关（仅用于评测 A/B），但仍要求 API Key
     * @return 至少包含原 query；改写失败/超时/空输出时仅返回原 query
     */
    public List<String> rewrite(String query, boolean force) {
        if (StrUtil.isBlank(query)) {
            return List.of();
        }
        var original = query.trim();
        var config = ragProperties.getRewrite();
        if (StrUtil.isBlank(config.getApiKey()) || (!force && !config.isEnabled())) {
            return List.of(original);
        }

        long start = System.nanoTime();
        try {
            var body = Map.of(
                    "model", config.getModel(),
                    "messages", List.of(
                            Map.of("role", "system", "content", SYSTEM_PROMPT),
                            Map.of("role", "user", "content", original)),
                    "temperature", config.getTemperature(),
                    "max_tokens", config.getMaxTokens(),
                    "stream", false);
            var response = HttpRequest.post(config.getBaseUrl())
                    .header("Authorization", "Bearer " + config.getApiKey())
                    .header("Content-Type", "application/json")
                    .timeout(Math.max(1, config.getTimeoutMs()))
                    .body(JSONUtil.toJsonStr(body))
                    .execute();
            if (response.getStatus() >= 400) {
                throw new IllegalStateException("改写 API 返回 HTTP " + response.getStatus()
                        + "：" + StrUtil.truncateUtf8(StrUtil.nullToEmpty(response.body()), 300));
            }
            var content = parseContent(response.body());
            var queries = buildQueries(original, content, config.getMaxQueries());
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            log.info("查询改写完成：{}ms，tokens={}，原始[{}] → {}",
                    elapsedMs, totalTokens(response.body()), original, queries);
            return queries;
        } catch (Exception e) {
            log.warn("查询改写失败，回退原 query：{}", e.getMessage());
            return List.of(original);
        }
    }

    /**
     * 从 chat completions 响应中取 choices[0].message.content；格式异常返回 null。
     */
    static String parseContent(String body) {
        try {
            var choices = JSONUtil.parseObj(body).getJSONArray("choices");
            if (choices == null || choices.isEmpty()) {
                return null;
            }
            var message = choices.getJSONObject(0).getJSONObject("message");
            return message == null ? null : message.getStr("content");
        } catch (RuntimeException e) {
            return null;
        }
    }

    static Integer totalTokens(String body) {
        try {
            var usage = JSONUtil.parseObj(body).getJSONObject("usage");
            return usage == null ? null : usage.getInt("total_tokens");
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 解析模型输出的 JSON 数组：原 query 固定第一，改写去重并按 maxQueries 截断；
     * 非 JSON/空数组时只返回原 query。
     */
    static List<String> buildQueries(String original, String content, int maxQueries) {
        var limit = Math.max(1, maxQueries);
        var queries = new ArrayList<String>();
        queries.add(original);
        if (StrUtil.isBlank(content)) {
            return queries;
        }
        var json = content.trim();
        int start = json.indexOf('[');
        int end = json.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return queries;
        }
        try {
            var array = JSONUtil.parseArray(json.substring(start, end + 1));
            for (Object item : array) {
                var candidate = StrUtil.trimToEmpty(String.valueOf(item));
                if (StrUtil.isBlank(candidate) || candidate.length() > 120) {
                    continue;
                }
                if (queries.stream().anyMatch(q -> q.equalsIgnoreCase(candidate))) {
                    continue;
                }
                queries.add(candidate);
                if (queries.size() >= limit) {
                    break;
                }
            }
        } catch (RuntimeException e) {
            return List.of(original);
        }
        return queries;
    }
}
