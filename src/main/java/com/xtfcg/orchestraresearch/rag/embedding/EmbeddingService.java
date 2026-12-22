package com.xtfcg.orchestraresearch.rag.embedding;
import com.xtfcg.orchestraresearch.cache.CacheBypass;
import com.xtfcg.orchestraresearch.cache.CacheDomain;
import com.xtfcg.orchestraresearch.cache.CacheKeys;
import com.xtfcg.orchestraresearch.cache.CacheService;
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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
    @Resource
    private CacheService cacheService;
    @Resource
    private CacheKeys cacheKeys;

    public EmbeddingService(VectorStoreConfig.EmbeddingModelConfig config, RagProperties ragProperties) {
        this.config = config;
        this.ragProperties = ragProperties;
    }

    /**
     * 批量嵌入：按单条文本内容哈希查缓存，未命中项再按 batchSize 分片请求；
     * 返回顺序与输入一一对应，失败项不写缓存。benchmark 可通过 {@link CacheBypass} 旁路。
     */
    public List<float[]> embed(List<String> texts) {
        if (CollUtil.isEmpty(texts)) {
            return List.of();
        }
        if (CacheBypass.isActive() || cacheService == null || cacheKeys == null
                || !cacheService.isEnabled(CacheDomain.EMBEDDING)) {
            return embedUncached(texts);
        }
        var dimensions = config.getDimensions();
        var keys = new ArrayList<String>(texts.size());
        var results = new float[texts.size()][];
        var missingKeys = new LinkedHashMap<String, String>();
        for (int i = 0; i < texts.size(); i++) {
            var text = texts.get(i);
            var key = cacheKeys.embedding(text, config.getModelName(), dimensions);
            keys.add(key);
            var cached = cacheService.get(CacheDomain.EMBEDDING, key, this::decodeVector);
            if (cached != null && cached.length == dimensions) {
                results[i] = cached;
            } else {
                missingKeys.putIfAbsent(key, text);
            }
        }
        if (!missingKeys.isEmpty()) {
            var vectors = embedUncached(new ArrayList<>(missingKeys.values()));
            if (vectors.size() != missingKeys.size()) {
                throw new EmbeddingException("embedding 数量与请求不一致");
            }
            var keyToVector = new LinkedHashMap<String, float[]>();
            int index = 0;
            for (var key : missingKeys.keySet()) {
                var vector = vectors.get(index++);
                keyToVector.put(key, vector);
                if (vector != null && vector.length == dimensions) {
                    try {
                        cacheService.put(CacheDomain.EMBEDDING, key, encodeVector(vector));
                    } catch (RuntimeException e) {
                        log.warn("写入 Embedding 缓存失败（忽略）: {}", e.getMessage());
                    }
                }
            }
            for (int i = 0; i < keys.size(); i++) {
                if (results[i] == null) {
                    results[i] = keyToVector.get(keys.get(i));
                }
            }
        }
        var output = new ArrayList<float[]>(texts.size());
        for (var vector : results) {
            output.add(vector);
        }
        return output;
    }

    private List<float[]> embedUncached(List<String> texts) {
        var batchSize = Math.max(1, ragProperties.getEmbeddingBatchSize());
        var vectors = new ArrayList<float[]>(texts.size());
        for (List<String> batch : ListUtil.partition(texts, batchSize)) {
            vectors.addAll(embedBatch(batch));
        }
        return vectors;
    }

    /** 向量缓存编码：little-endian float32 → Base64，外层带 schema/dims */
    String encodeVector(float[] vector) {
        var buffer = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (float value : vector) {
            buffer.putFloat(value);
        }
        return JSONUtil.createObj()
                .set("schema", 1)
                .set("dims", vector.length)
                .set("encoding", "f32base64")
                .set("data", Base64.getEncoder().encodeToString(buffer.array()))
                .toString();
    }

    /** 向量缓存解码：schema/维度/长度不合法时抛异常，由 CacheService 删除损坏值并按 miss 处理 */
    float[] decodeVector(String raw) {
        var obj = JSONUtil.parseObj(raw);
        if (obj.getInt("schema", -1) != 1) {
            throw new IllegalArgumentException("unsupported embedding cache schema");
        }
        var dims = obj.getInt("dims", -1);
        if (dims != config.getDimensions()) {
            throw new IllegalArgumentException("embedding cache dims mismatch: " + dims);
        }
        var data = obj.getStr("data");
        if (StrUtil.isBlank(data)) {
            throw new IllegalArgumentException("embedding cache missing data");
        }
        var bytes = Base64.getDecoder().decode(data);
        if (bytes.length != dims * Float.BYTES) {
            throw new IllegalArgumentException("embedding cache bytes length mismatch");
        }
        var buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        var vector = new float[dims];
        for (int i = 0; i < dims; i++) {
            vector[i] = buffer.getFloat();
        }
        return vector;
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
