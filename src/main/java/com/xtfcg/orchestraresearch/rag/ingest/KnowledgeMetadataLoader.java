package com.xtfcg.orchestraresearch.rag.ingest;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内置知识库标签加载器：读取 knowledge-base/metadata.yaml。
 * 缺失或格式非法时回退 general/other（生产域查不到，启动摘要会告警）。
 */
@Slf4j
@Component
public class KnowledgeMetadataLoader {

    static final String METADATA_LOCATION = "knowledge-base/metadata.yaml";

    private final Resource resource;

    public KnowledgeMetadataLoader() {
        this(new ClassPathResource(METADATA_LOCATION));
    }

    KnowledgeMetadataLoader(Resource resource) {
        this.resource = resource;
    }

    public MetadataCatalog load() {
        if (!resource.exists()) {
            log.warn("未找到内置知识库元数据 {}，全部内置文档按 general/other 处理", METADATA_LOCATION);
            return MetadataCatalog.fallback();
        }
        try (InputStream in = resource.getInputStream()) {
            var root = new Yaml().load(in);
            if (!(root instanceof Map<?, ?> map)) {
                log.warn("内置知识库元数据格式非法，回退 general/other");
                return MetadataCatalog.fallback();
            }
            var defaults = parse(map.get("defaults"), DocMetadata.BUILTIN_FALLBACK, "defaults");
            var files = new LinkedHashMap<String, DocMetadata>();
            if (map.get("files") instanceof Map<?, ?> fileMap) {
                for (var entry : fileMap.entrySet()) {
                    var name = String.valueOf(entry.getKey());
                    files.put(name, parse(entry.getValue(), defaults, name));
                }
            }
            return new MetadataCatalog(defaults, files);
        } catch (Exception e) {
            log.warn("内置知识库元数据加载失败，回退 general/other: {}", e.getMessage());
            return MetadataCatalog.fallback();
        }
    }

    private static DocMetadata parse(Object raw, DocMetadata fallback, String name) {
        if (!(raw instanceof Map<?, ?> map)) {
            return fallback;
        }
        var metadata = new DocMetadata(stringValue(map.get("domain")), stringValue(map.get("doc_type")));
        if (!metadata.isValid()) {
            log.warn("内置知识库元数据项非法，按 {} 处理: {}", fallback, name);
            return fallback;
        }
        return metadata;
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * 目录解析结果：按文件名匹配覆盖项，未命中用 defaults。
     */
    public record MetadataCatalog(DocMetadata defaults, Map<String, DocMetadata> files) {

        public MetadataCatalog {
            files = files == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(files));
        }

        public static MetadataCatalog fallback() {
            return new MetadataCatalog(DocMetadata.BUILTIN_FALLBACK, Map.of());
        }

        public DocMetadata resolve(String fileName) {
            return files.getOrDefault(fileName, defaults);
        }
    }
}
