package com.xtfcg.orchestraresearch.rag.embedding;
import com.xtfcg.orchestraresearch.observability.ExternalCallCounter;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.collection.ListUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HttpRequest;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 嵌入服务：hutool 直连 OpenAI 兼容 /embeddings 端点（默认智谱 embedding-3）
 * <p>
 * 与聊天模型一致采用手写客户端（不用 DashScope 自动配置）：
 * 请求显式携带 dimensions 参数，响应逐条校验维度，与 pgvector 列定义（同一配置值生成）形成双重保险。
 * 连接类异常按配置重试（1s/2s 退避）；HTTP 4xx/5xx 与响应格式错误重试无意义，直接抛出。
 */
@Slf4j
@Component
public class EmbeddingService {

    private final VectorStoreConfig.EmbeddingModelConfig config;
    private final RagProperties ragProperties;
    @Resource
    private ExternalCallCounter externalCallCounter;

    public EmbeddingService(VectorStoreConfig.EmbeddingModelConfig config, RagProperties ragProperties) {
        this.config = config;
        this.ragProperties = ragProperties;
    }

    /**
     * 批量嵌入：按 batchSize 分片请求（嵌入 API 单次输入有长度限制）
     *
     * @param texts 待嵌入文本（非空）
     * @return 与输入顺序一一对应的向量列表
     */
    public List<float[]> embed(List<String> texts) {
        if (CollUtil.isEmpty(texts)) {
            return List.of();
        }
        var batchSize = Math.max(1, ragProperties.getEmbeddingBatchSize());
        var vectors = new ArrayList<float[]>(texts.size());
        for (List<String> batch : ListUtil.partition(texts, batchSize)) {
            vectors.addAll(embedBatch(batch));
        }
        return vectors;
    }

    /**
     * 单批嵌入：重试耗尽或响应非法时抛 EmbeddingException
     */
    List<float[]> embedBatch(List<String> batch) {
        var url = StrUtil.addSuffixIfNot(StrUtil.nullToEmpty(config.getBaseUrl()), "/") + "embeddings";
        var body = Map.of(
                "model", config.getModelName(),
                "input", batch,
                "dimensions", config.getDimensions());

        for (int attempt = 0; ; attempt++) {
            if (externalCallCounter != null) {
                externalCallCounter.embedding(batch.size());
            }
            try {
                var resp = HttpRequest.post(url)
                        .header("Authorization", "Bearer " + config.getApiKey())
                        .header("Content-Type", "application/json")
                        .timeout(config.getTimeoutMs())
                        .body(JSONUtil.toJsonStr(body))
                        .execute();
                if (resp.getStatus() >= 400) {
                    // 鉴权/参数类错误重试无意义，直接失败
                    throw new EmbeddingException(StrUtil.format(
                            "嵌入 API 返回 HTTP {}：{}", resp.getStatus(),
                            StrUtil.truncateUtf8(StrUtil.nullToEmpty(resp.body()), 500)));
                }
                return parseEmbeddings(resp.body(), config.getDimensions());
            } catch (EmbeddingException e) {
                throw e;
            } catch (Exception e) {
                if (attempt >= config.getMaxRetries()) {
                    throw new EmbeddingException(StrUtil.format("嵌入请求失败（重试 {} 次耗尽）：{}",
                            config.getMaxRetries(), e.getMessage()), e);
                }
                log.warn("嵌入请求失败，{}ms 后重试（{}/{}）：{}",
                        1000L * (attempt + 1), attempt + 1, config.getMaxRetries(), e.getMessage());
                try {
                    Thread.sleep(1000L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new EmbeddingException("嵌入请求重试等待被中断", ie);
                }
            }
        }
    }

    /**
     * 解析嵌入响应：按 index 排序保证与请求顺序一致，逐条校验维度。
     * 包内可见便于单元测试。
     */
    static List<float[]> parseEmbeddings(String body, int expectedDim) {
        JSONObject obj;
        try {
            obj = JSONUtil.parseObj(body);
        } catch (RuntimeException e) {
            throw new EmbeddingException("嵌入响应不是合法 JSON：" + StrUtil.truncateUtf8(body, 300));
        }
        JSONArray data = obj.getJSONArray("data");
        if (data == null || data.isEmpty()) {
            throw new EmbeddingException("嵌入响应缺少 data 字段：" + StrUtil.truncateUtf8(body, 300));
        }

        List<JSONObject> items = new ArrayList<>(data.size());
        for (Object item : data) {
            if (!(item instanceof JSONObject jo) || jo.getJSONArray("embedding") == null) {
                throw new EmbeddingException("嵌入响应 data 元素缺少 embedding 字段");
            }
            items.add(jo);
        }
        items.sort(Comparator.comparingInt(o -> o.getInt("index", 0)));

        var vectors = new ArrayList<float[]>(items.size());
        for (JSONObject item : items) {
            JSONArray arr = item.getJSONArray("embedding");
            float[] vec = new float[arr.size()];
            for (int i = 0; i < arr.size(); i++) {
                vec[i] = arr.getDouble(i).floatValue();
            }
            if (vec.length != expectedDim) {
                throw new EmbeddingException(StrUtil.format(
                        "嵌入响应维度不符：期望 {}，实际 {}（请检查 embedding-model.dimensions 与模型配置）",
                        expectedDim, vec.length));
            }
            vectors.add(vec);
        }
        return vectors;
    }
}
