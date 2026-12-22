package com.xtfcg.orchestraresearch.cache;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * 缓存 Key 构造：字段规范化后拼成 canonical 串，再 SHA-256 截断 32 位；
 * 最终形态 {@code CACHE:RAG:v1:<hash>}，不包含原始 query 文本。
 */
@Component
public class CacheKeys {

    private static final String SCHEMA = "v1";
    private static final String FIELD_SEPARATOR = "\u001f";
    private static final String LIST_SEPARATOR = "\u001e";

    private final CacheProperties properties;

    public CacheKeys(CacheProperties properties) {
        this.properties = properties;
    }

    public String rag(String query, int topK, SearchFilter filter, String configFingerprint, long kbVersion) {
        var safeFilter = filter == null ? SearchFilter.none() : filter;
        return key("RAG",
                normalize(query),
                String.valueOf(topK),
                safeFilter.domain(),
                safeFilter.docType(),
                StrUtil.nullToEmpty(configFingerprint),
                String.valueOf(kbVersion));
    }

    public String embedding(String text, String modelName, int dimensions) {
        return key("EMB",
                normalize(text),
                StrUtil.nullToEmpty(modelName),
                String.valueOf(dimensions));
    }

    public String search(List<String> effectiveQueries, int maxResults, int contentBytes) {
        var queries = effectiveQueries == null ? List.<String>of()
                : effectiveQueries.stream().map(CacheKeys::normalize).toList();
        return key("SEARCH",
                String.join(LIST_SEPARATOR, queries),
                String.valueOf(maxResults),
                String.valueOf(contentBytes));
    }

    public String rewrite(String query, String model, int maxQueries) {
        return key("REWRITE",
                normalize(query),
                StrUtil.nullToEmpty(model),
                String.valueOf(maxQueries));
    }

    public String kbVersionKey() {
        return keyPrefix() + ":KB:VERSION";
    }

    private String key(String name, String... fields) {
        var canonical = new StringBuilder(SCHEMA);
        for (String field : fields) {
            canonical.append(FIELD_SEPARATOR).append(field == null ? "" : field);
        }
        var hash = DigestUtil.sha256Hex(canonical.toString()).substring(0, 32);
        return keyPrefix() + ":" + name + ":" + SCHEMA + ":" + hash;
    }

    private String keyPrefix() {
        return StrUtil.blankToDefault(properties.getKeyPrefix(), "CACHE").trim();
    }

    /** NFC + trim + 折叠空白 + 拉丁小写；空值归一为空串 */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        var nfc = Normalizer.normalize(text, Normalizer.Form.NFC);
        return nfc.replaceAll("[\\s\\u00A0]+", " ").trim().toLowerCase(Locale.ROOT);
    }
}
