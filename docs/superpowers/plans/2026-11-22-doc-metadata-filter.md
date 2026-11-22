# 知识库文档标签与检索过滤实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 给知识文档增加 `domain` / `doc_type` 标签，把生产检索过滤下推到 pgvector 与 ES 两个通道，默认只查 `ai_industry` 域，同时保持 benchmark 端点默认全库可比。

**Architecture:** 标签在导入时写入两张表与 ES 文档；启动时按 `knowledge-base/metadata.yaml` 对已 SUCCESS 的内置文档做幂等回填（不重导）。生产入口 `HybridRagSearchService` 从 `xtfcg.rag.retrieval` 构造 `SearchFilter`，经 `HybridRetriever` 传给两个通道；`/knowledge/benchmark` 默认传空 filter，保持 52 题基线。

**Tech Stack:** Java 17、Spring Boot 3.5.14、JdbcTemplate + pgvector、Elasticsearch Java Client、SnakeYAML（Spring Boot 传递依赖）、JUnit 5 + Mockito + AssertJ。

**Spec:** `docs/superpowers/specs/2026-11-22-doc-metadata-filter-design.md`

## Global Constraints

- 不新增 Maven 依赖；YAML 使用 Spring Boot 已带的 SnakeYAML。
- 保留现有方法重载（3 参 `submit`、3 参 `searchSimilar`、2 参 `searchHits`、4 参 `insertChunks`、7 参 `upsertImportRecord`、4 参 `saveChunks`），默认行为不变。
- `DocMetadata`、`SearchFilter` 都放 `com.xtfcg.orchestraresearch.rag` 根包，避免 `rag.store` 与 `rag.retrieval` 包循环。
- 过滤必须同时下推到 pgvector 与 ES；不允许只在结果上后过滤。
- `/knowledge/benchmark` 不传 `domain`/`docType` 时保持全库检索，52 题基线必须仍为 hybrid R@3 94.2% / P@3 36.5% / MRR 0.789 / NDCG 0.824。
- 不执行 `reimport.py wipe`；存量标签靠启动回填。
- 跑 Maven 测试前先停掉 :8090 对应 Java 进程（`target` 争用会卡住），测完再重启应用。
- 每个 Task 的 commit 前按项目约定先向用户确认；commit message 用中文短句。
- 只跑受影响模块的定向测试，不跑全量 `mvn test`。

---

## 文件结构

| 文件 | 责任 |
|---|---|
| `src/main/java/com/xtfcg/orchestraresearch/rag/DocMetadata.java` | 文档标签值对象、默认值、格式校验 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/SearchFilter.java` | 检索过滤条件（空=不过滤） |
| `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeMetadataLoader.java` | 读取 `knowledge-base/metadata.yaml`，按文件名解析标签 |
| `src/main/resources/knowledge-base/metadata.yaml` | 内置文档标签配置 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/config/RagProperties.java` | 新增 `retrieval.domain` / `docType` |
| `src/main/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepository.java` | 两表加列、写入标签、SQL 过滤、回填、域统计 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/store/EsDocumentStore.java` | ES mapping、写入标签、`update_by_query` 回填 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/RagSearchService.java` | 新增带 filter 的接口方法 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/EsRagSearchService.java` | ES 通道过滤 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRetriever.java` | 两通道过滤透传 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRagSearchService.java` | 生产 filter 入口 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/ImportTask.java` | 任务持有标签 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeImportService.java` | 导入写标签、回填、重导保留标签 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/PendingImportRecoverer.java` | 残留重导保留标签 |
| `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/BuiltinKnowledgeInitializer.java` | 解析 metadata、跳过 sidecar、回填、域摘要 |
| `src/main/java/com/xtfcg/orchestraresearch/controller/KnowledgeController.java` | upload/benchmark 可选标签参数 |
| `src/main/resources/application.yaml` | `retrieval.domain: ai_industry` |

---

### Task 1: 标签与过滤基础类型 + 配置

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/rag/DocMetadata.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/rag/SearchFilter.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/config/RagProperties.java`
- Modify: `src/main/resources/application.yaml:284-298`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/DocMetadataTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/SearchFilterTest.java`

**Interfaces:**
- Produces: `DocMetadata(String domain, String docType)`，常量 `UPLOAD_DEFAULT`、`BUILTIN_FALLBACK`，方法 `isValid()`、`ofOrDefault(String,String)`。
- Produces: `SearchFilter(String domain, String docType)`，方法 `none()`、`hasDomain()`、`hasDocType()`。
- Produces: `RagProperties#getRetrieval()`，字段 `domain`、`docType`，默认空字符串。

- [ ] **Step 1: 写失败测试**

`src/test/java/com/xtfcg/orchestraresearch/rag/DocMetadataTest.java`:

```java
package com.xtfcg.orchestraresearch.rag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DocMetadataTest {

    @Test
    void validLowercaseTagsPass() {
        assertThat(new DocMetadata("ai_industry", "report").isValid()).isTrue();
        assertThat(new DocMetadata("general", "upload").isValid()).isTrue();
    }

    @Test
    void blankOrUppercaseTagsAreInvalid() {
        assertThat(new DocMetadata("", "report").isValid()).isFalse();
        assertThat(new DocMetadata("ai_industry", "").isValid()).isFalse();
        assertThat(new DocMetadata("AI_industry", "report").isValid()).isFalse();
        assertThat(new DocMetadata("ai industry", "report").isValid()).isFalse();
    }

    @Test
    void ofOrDefaultFillsBlankFieldsIndividually() {
        assertThat(DocMetadata.ofOrDefault(null, null))
                .isEqualTo(new DocMetadata("general", "upload"));
        assertThat(DocMetadata.ofOrDefault("ai_industry", " "))
                .isEqualTo(new DocMetadata("ai_industry", "upload"));
    }

    @Test
    void nullFieldsBecomeEmptyStrings() {
        assertThat(new DocMetadata(null, null)).isEqualTo(new DocMetadata("", ""));
    }
}
```

`src/test/java/com/xtfcg/orchestraresearch/rag/SearchFilterTest.java`:

```java
package com.xtfcg.orchestraresearch.rag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchFilterTest {

    @Test
    void noneHasNoDimensions() {
        var filter = SearchFilter.none();
        assertThat(filter.hasDomain()).isFalse();
        assertThat(filter.hasDocType()).isFalse();
    }

    @Test
    void blankValuesAreTreatedAsAbsent() {
        var filter = new SearchFilter(" ", null);
        assertThat(filter.hasDomain()).isFalse();
        assertThat(filter.hasDocType()).isFalse();
    }

    @Test
    void providedValuesAreExposed() {
        var filter = new SearchFilter("ai_industry", "report");
        assertThat(filter.hasDomain()).isTrue();
        assertThat(filter.hasDocType()).isTrue();
        assertThat(filter.domain()).isEqualTo("ai_industry");
        assertThat(filter.docType()).isEqualTo("report");
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

先停 :8090：

```bash
for pid in $(netstat -ano | grep ':8090' | grep LISTENING | awk '{print $NF}' | sort -u); do taskkill //PID $pid //F; done
```

Run: `./mvnw -Dtest=DocMetadataTest,SearchFilterTest test`
Expected: 编译失败，提示找不到 `DocMetadata` / `SearchFilter`。

- [ ] **Step 3: 实现 DocMetadata**

`src/main/java/com/xtfcg/orchestraresearch/rag/DocMetadata.java`:

```java
package com.xtfcg.orchestraresearch.rag;

import java.util.regex.Pattern;

/**
 * 知识文档标签：domain 用于生产检索域过滤，doc_type 用于类型过滤。
 * 值为小写字符串；空值非法，调用方用默认值兜底。
 */
public record DocMetadata(String domain, String docType) {

    private static final Pattern DOMAIN_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern DOC_TYPE_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");

    /** 未显式标注的上传文档：不进入 ai_industry 生产域 */
    public static final DocMetadata UPLOAD_DEFAULT = new DocMetadata("general", "upload");
    /** 内置文档缺失/非法元数据时的兜底：不进入生产域 */
    public static final DocMetadata BUILTIN_FALLBACK = new DocMetadata("general", "other");

    public DocMetadata {
        domain = domain == null ? "" : domain.trim();
        docType = docType == null ? "" : docType.trim();
    }

    public boolean isValid() {
        return DOMAIN_PATTERN.matcher(domain).matches() && DOC_TYPE_PATTERN.matcher(docType).matches();
    }

    /** 上传参数逐项回退默认值：domain/docType 为空时分别用 general/upload。 */
    public static DocMetadata ofOrDefault(String domain, String docType) {
        var safeDomain = domain == null || domain.isBlank() ? UPLOAD_DEFAULT.domain() : domain.trim();
        var safeDocType = docType == null || docType.isBlank() ? UPLOAD_DEFAULT.docType() : docType.trim();
        return new DocMetadata(safeDomain, safeDocType);
    }
}
```

- [ ] **Step 4: 实现 SearchFilter**

`src/main/java/com/xtfcg/orchestraresearch/rag/SearchFilter.java`:

```java
package com.xtfcg.orchestraresearch.rag;

/**
 * 检索过滤条件：空字符串表示该维度不过滤。
 */
public record SearchFilter(String domain, String docType) {

    public SearchFilter {
        domain = domain == null ? "" : domain.trim();
        docType = docType == null ? "" : docType.trim();
    }

    public static SearchFilter none() {
        return new SearchFilter("", "");
    }

    public boolean hasDomain() {
        return !domain.isEmpty();
    }

    public boolean hasDocType() {
        return !docType.isEmpty();
    }
}
```

- [ ] **Step 5: 增加 Retrieval 配置**

在 `RagProperties` 的字段区（`rewrite` 之后）加：

```java
    /** 生产检索过滤（RagTool / Researcher 预检索使用；benchmark 端点默认不受影响） */
    private Retrieval retrieval = new Retrieval();
```

在类尾部（`Rerank` 之前或之后）加：

```java
    @Data
    public static class Retrieval {
        /** 生产检索域；空字符串=不过滤 */
        private String domain = "";
        /** 生产检索文档类型；空字符串=不按类型过滤 */
        private String docType = "";
    }
```

在 `application.yaml` 的 `xtfcg.rag` 下（`index-name` 之后、`hybrid` 之前）加：

```yaml
    retrieval:
      domain: ai_industry   # 生产检索只查该域；空字符串=不过滤
      doc-type: ""          # 可选；空字符串=不按类型过滤
```

- [ ] **Step 6: 跑测试确认通过**

Run: `./mvnw -Dtest=DocMetadataTest,SearchFilterTest test`
Expected: `Tests run: 7, Failures: 0, Errors: 0`（4 + 3 个用例）。

- [ ] **Step 7: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/rag/DocMetadata.java \
  src/main/java/com/xtfcg/orchestraresearch/rag/SearchFilter.java \
  src/main/java/com/xtfcg/orchestraresearch/rag/config/RagProperties.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/DocMetadataTest.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/SearchFilterTest.java
git commit -m "feat(rag): 文档标签与检索过滤基础类型"
```

注意：`src/main/resources/application.yaml` 里还有之前未提交的运行配置（模型切换、timeoutMs、sectioned-enabled、upload-dir 等），**不要把整个文件加进本提交**。`retrieval` 配置保留在工作区供验收使用；若用户要求提交该行，再单独挑 hunk。

---

### Task 2: metadata.yaml 与加载器

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeMetadataLoader.java`
- Create: `src/main/resources/knowledge-base/metadata.yaml`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeMetadataLoaderTest.java`

**Interfaces:**
- Consumes: `DocMetadata`、`DocMetadata.BUILTIN_FALLBACK`
- Produces: `KnowledgeMetadataLoader#load()` 返回 `KnowledgeMetadataLoader.MetadataCatalog`；`MetadataCatalog#resolve(String fileName)` 返回 `DocMetadata`；`MetadataCatalog#defaults()`。

- [ ] **Step 1: 写失败测试**

`src/test/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeMetadataLoaderTest.java`:

```java
package com.xtfcg.orchestraresearch.rag.ingest;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeMetadataLoaderTest {

    private static KnowledgeMetadataLoader loader(String yaml) {
        return new KnowledgeMetadataLoader(
                new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void defaultsAndFileOverridesAreResolvedByFileName() {
        var catalog = loader("""
                defaults:
                  domain: ai_industry
                  doc_type: report
                files:
                  a.docx:
                    domain: ai_agent
                    doc_type: paper
                """).load();

        assertThat(catalog.resolve("a.docx")).isEqualTo(new DocMetadata("ai_agent", "paper"));
        assertThat(catalog.resolve("b.md")).isEqualTo(new DocMetadata("ai_industry", "report"));
    }

    @Test
    void missingFileFallsBackToGeneralOther() {
        var catalog = new KnowledgeMetadataLoader(
                new ClassPathResource("knowledge-base/not-exist.yaml")).load();

        assertThat(catalog.resolve("a.md")).isEqualTo(DocMetadata.BUILTIN_FALLBACK);
    }

    @Test
    void invalidEntryFallsBackToDefaults() {
        var catalog = loader("""
                defaults:
                  domain: ai_industry
                  doc_type: report
                files:
                  bad.docx:
                    domain: "AI Industry"
                    doc_type: report
                """).load();

        assertThat(catalog.resolve("bad.docx")).isEqualTo(new DocMetadata("ai_industry", "report"));
        assertThat(catalog.resolve("ok.md")).isEqualTo(new DocMetadata("ai_industry", "report"));
    }

    @Test
    void invalidDefaultsFallBackToBuiltinFallback() {
        var catalog = loader("""
                defaults:
                  domain: ""
                  doc_type: report
                """).load();

        assertThat(catalog.resolve("a.md")).isEqualTo(DocMetadata.BUILTIN_FALLBACK);
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `./mvnw -Dtest=KnowledgeMetadataLoaderTest test`
Expected: 编译失败，找不到 `KnowledgeMetadataLoader`。

- [ ] **Step 3: 实现加载器**

`src/main/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeMetadataLoader.java`:

```java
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
```

- [ ] **Step 4: 创建 metadata.yaml**

`src/main/resources/knowledge-base/metadata.yaml`:

```yaml
# 内置知识库文档标签。
# defaults 适用于 knowledge-base 下未单独列出的文档；files 按文件名覆盖。
defaults:
  domain: ai_industry
  doc_type: report

files:
  AI_industry_trend_2026.docx:
    domain: ai_industry
    doc_type: report
  agent_research_paper.docx:
    domain: ai_agent
    doc_type: paper
  ai_research_assistant_product.docx:
    domain: ai_product
    doc_type: product
  spring_boot_coding_standards.docx:
    domain: engineering
    doc_type: spec
  tavily_rag_guide.docx:
    domain: ai_rag
    doc_type: guide
```

- [ ] **Step 5: 跑测试确认通过**

Run: `./mvnw -Dtest=KnowledgeMetadataLoaderTest test`
Expected: `Tests run: 4, Failures: 0, Errors: 0`。

- [ ] **Step 6: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeMetadataLoader.java \
  src/main/resources/knowledge-base/metadata.yaml \
  src/test/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeMetadataLoaderTest.java
git commit -m "feat(rag): 内置知识库元数据加载"
```

---

### Task 3: pgvector 标签列、写入、过滤与回填

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepository.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepositoryTest.java`

**Interfaces:**
- Consumes: `DocMetadata`、`SearchFilter`
- Produces:
  - `insertChunks(String, SourceType, String, List<ChunkWithVector>, DocMetadata)`
  - `searchSimilar(float[], int, double, SearchFilter)`
  - `updateMetadata(String fileHash, DocMetadata metadata)`
  - `countDocsByDomain()` 返回 `Map<String,Integer>`
  - `upsertImportRecord(..., String filePath, DocMetadata metadata)`
  - `ImportRecord` 新增 `domain`、`docType` 字段与 `metadata()` 方法。

- [ ] **Step 1: 更新/新增失败测试**

在 `PgVectorRepositoryTest` 中：

1. 现有 `searchSimilarBuildsSqlWithMinScoreInWhereAndReturnsHits` 保持 3 参调用，参数个数仍为 7（sql、mapper、lit、lit、minScore、lit、topK）。
2. 新增：

```java
    @Test
    void searchSimilarAppendsDomainAndDocTypeFilters() {
        ReflectionTestUtils.setField(repository, "available", true);
        when(jdbcTemplate.query(anyString(), (RowMapper) any(), any(Object[].class))).thenAnswer(inv -> {
            var args = inv.getArguments();
            var sql = (String) args[0];
            assertThat(sql)
                    .contains("AND domain = ?")
                    .contains("AND doc_type = ?")
                    .contains("ORDER BY embedding <=> ?::vector LIMIT ?");
            // sql, mapper, lit, lit, minScore, domain, docType, lit, topK
            assertThat(args).hasSize(9);
            assertThat(args[5]).isEqualTo("ai_industry");
            assertThat(args[6]).isEqualTo("report");
            assertThat(args[8]).isEqualTo(3);
            return List.of();
        });

        repository.searchSimilar(new float[]{0.1f}, 3, 0.35,
                new SearchFilter("ai_industry", "report"));

        verify(jdbcTemplate).query(anyString(), (RowMapper) any(), any(Object[].class));
    }

    @Test
    void updateMetadataUpdatesChunksAndImportRecord() {
        ReflectionTestUtils.setField(repository, "available", true);

        repository.updateMetadata("hash-a", new DocMetadata("ai_industry", "report"));

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, org.mockito.Mockito.times(2))
                .update(sqlCaptor.capture(), any(), any(), any());
        assertThat(sqlCaptor.getAllValues())
                .anyMatch(s -> s.contains("knowledge_chunks SET domain"))
                .anyMatch(s -> s.contains("knowledge_import_record SET domain"));
    }

    @Test
    void countDocsByDomainMapsRows() {
        ReflectionTestUtils.setField(repository, "available", true);
        org.mockito.Mockito.doAnswer(inv -> {
            var handler = (org.springframework.jdbc.core.RowCallbackHandler) inv.getArgument(1);
            var rs = mock(ResultSet.class);
            when(rs.getString(1)).thenReturn("ai_industry");
            when(rs.getInt(2)).thenReturn(25);
            handler.processRow(rs);
            return null;
        }).when(jdbcTemplate).query(anyString(),
                any(org.springframework.jdbc.core.RowCallbackHandler.class));

        assertThat(repository.countDocsByDomain()).containsEntry("ai_industry", 25);
    }
```

3. 新增写入列测试：

```java
    @Test
    void insertChunksWritesMetadataColumns() {
        ReflectionTestUtils.setField(repository, "available", true);
        when(jdbcTemplate.batchUpdate(anyString(), anyList(), anyInt(), any()))
                .thenReturn(new int[][]{{1}});

        repository.insertChunks("a.docx", SourceType.BUILTIN, "hash-a",
                List.of(new PgVectorRepository.ChunkWithVector(0, "内容", new float[]{0.1f})),
                new DocMetadata("ai_industry", "report"));

        var sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).batchUpdate(sqlCaptor.capture(), anyList(), anyInt(), any());
        assertThat(sqlCaptor.getValue()).contains("domain, doc_type");
    }
```

需要 import `anyList`、`anyInt`。

4. 所有 `new PgVectorRepository.ImportRecord(...)` 构造从 7 参改为 9 参，末尾补 `"general", "upload"`。搜索本文件中的 `ImportRecord` 并全部更新。

- [ ] **Step 2: 跑测试确认失败**

Run: `./mvnw -Dtest=PgVectorRepositoryTest test`
Expected: 编译失败（缺少新方法/字段）。

- [ ] **Step 3: 加列与写入标签**

在 `initSchema()` 的 heading 补列之后加：

```java
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS domain VARCHAR(64) NOT NULL DEFAULT 'general'""",
                    TABLE_CHUNKS));
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'other'""",
                    TABLE_CHUNKS));
```

在 `file_path` 补列之后加：

```java
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS domain VARCHAR(64) NOT NULL DEFAULT 'general'""",
                    TABLE_IMPORT_RECORD));
            jdbcTemplate.execute(StrUtil.format("""
                    ALTER TABLE {} ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'other'""",
                    TABLE_IMPORT_RECORD));
```

把 `insertChunks` 改为重载：

```java
    public int insertChunks(String sourceName, SourceType sourceType, String fileHash,
                            List<ChunkWithVector> chunks) {
        return insertChunks(sourceName, sourceType, fileHash, chunks, DocMetadata.BUILTIN_FALLBACK);
    }

    public int insertChunks(String sourceName, SourceType sourceType, String fileHash,
                            List<ChunkWithVector> chunks, DocMetadata metadata) {
        var sql = StrUtil.format("""
                INSERT INTO {} (source_name, source_type, file_hash, chunk_index, heading, content,
                                domain, doc_type, embedding)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::vector)""", TABLE_CHUNKS);
        var name = StrUtil.truncateUtf8(sourceName, 255);
        var type = sourceType.name().toLowerCase(Locale.ROOT);
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        var rows = jdbcTemplate.batchUpdate(sql, chunks, 50, (ps, c) -> {
            ps.setString(1, name);
            ps.setString(2, type);
            ps.setString(3, fileHash);
            ps.setInt(4, c.index());
            ps.setString(5, StrUtil.truncateUtf8(c.heading(), 512));
            ps.setString(6, c.text());
            ps.setString(7, meta.domain());
            ps.setString(8, meta.docType());
            ps.setString(9, toVectorLiteral(c.vector()));
        });
        var count = 0;
        for (int[] batch : rows) {
            for (int row : batch) {
                count += row;
            }
        }
        return count;
    }
```

加 import：`com.xtfcg.orchestraresearch.rag.DocMetadata`、`com.xtfcg.orchestraresearch.rag.SearchFilter`、`java.util.ArrayList`、`java.util.Map`、`java.util.LinkedHashMap`。

- [ ] **Step 4: 实现带过滤的向量检索**

```java
    public List<VectorHit> searchSimilar(float[] query, int topK, double minScore) {
        return searchSimilar(query, topK, minScore, SearchFilter.none());
    }

    public List<VectorHit> searchSimilar(float[] query, int topK, double minScore, SearchFilter filter) {
        if (!isAvailable()) {
            degradeOnce("searchSimilar");
            return List.of();
        }
        var safeFilter = filter == null ? SearchFilter.none() : filter;
        var sql = new StringBuilder("""
                SELECT source_name, file_hash, chunk_index, heading, content, 1 - (embedding <=> ?::vector) AS score
                FROM %s WHERE 1 - (embedding <=> ?::vector) >= ?
                """.formatted(TABLE_CHUNKS));
        var lit = toVectorLiteral(query);
        var args = new ArrayList<Object>();
        args.add(lit);
        args.add(lit);
        args.add(minScore);
        if (safeFilter.hasDomain()) {
            sql.append(" AND domain = ?");
            args.add(safeFilter.domain());
        }
        if (safeFilter.hasDocType()) {
            sql.append(" AND doc_type = ?");
            args.add(safeFilter.docType());
        }
        sql.append(" ORDER BY embedding <=> ?::vector LIMIT ?");
        args.add(lit);
        args.add(topK);
        try {
            return jdbcTemplate.query(sql.toString(), (rs, i) -> new VectorHit(
                    rs.getString("source_name"), rs.getString("file_hash"),
                    rs.getInt("chunk_index"), rs.getString("heading"),
                    rs.getString("content"), rs.getDouble("score")), args.toArray());
        } catch (DataAccessException e) {
            log.warn("向量检索失败（降级返回空结果）: {}", e.getMessage());
            return List.of();
        }
    }
```

- [ ] **Step 5: 实现回填与域统计**

```java
    /**
     * 只更新标签，不重导内容（启动回填）。
     */
    public void updateMetadata(String fileHash, DocMetadata metadata) {
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        jdbcTemplate.update(StrUtil.format(
                        "UPDATE {} SET domain = ?, doc_type = ? WHERE file_hash = ?", TABLE_CHUNKS),
                meta.domain(), meta.docType(), fileHash);
        jdbcTemplate.update(StrUtil.format(
                        "UPDATE {} SET domain = ?, doc_type = ? WHERE file_hash = ?", TABLE_IMPORT_RECORD),
                meta.domain(), meta.docType(), fileHash);
    }

    /**
     * 各 domain 的文档数（按 file_hash 去重），启动摘要用。
     */
    public Map<String, Integer> countDocsByDomain() {
        if (!isAvailable()) {
            return Map.of();
        }
        var sql = StrUtil.format(
                "SELECT domain, count(DISTINCT file_hash) FROM {} GROUP BY domain", TABLE_CHUNKS);
        var result = new LinkedHashMap<String, Integer>();
        try {
            jdbcTemplate.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                    result.put(rs.getString(1), rs.getInt(2)));
            return result;
        } catch (DataAccessException e) {
            log.warn("知识库域分布统计失败: {}", e.getMessage());
            return Map.of();
        }
    }
```

- [ ] **Step 6: 扩展 ImportRecord 与 upsert**

`ImportRecord` 改为：

```java
    public record ImportRecord(String fileName, String fileHash, String sourceType, String status,
                               int chunkCount, String errorMsg, String filePath,
                               String domain, String docType) {
        public DocMetadata metadata() {
            return new DocMetadata(domain, docType);
        }
    }
```

`findByHash` 与 `listImportRecords` 的 SELECT 末尾加 `, domain, doc_type`；两个 RowMapper 末尾加：

```java
                    rs.getString("domain"),
                    rs.getString("doc_type")
```

`upsertImportRecord` 改为重载：

```java
    public void upsertImportRecord(String fileName, String fileHash, SourceType sourceType, String status,
                                   int chunkCount, String errorMsg, String filePath) {
        upsertImportRecord(fileName, fileHash, sourceType, status, chunkCount, errorMsg, filePath,
                DocMetadata.BUILTIN_FALLBACK);
    }

    public void upsertImportRecord(String fileName, String fileHash, SourceType sourceType, String status,
                                   int chunkCount, String errorMsg, String filePath, DocMetadata metadata) {
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        var sql = StrUtil.format("""
                INSERT INTO {} (file_name, file_hash, source_type, status, chunk_count, error_msg,
                                file_path, domain, doc_type)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (file_hash) DO UPDATE SET
                  file_name = EXCLUDED.file_name,
                  source_type = EXCLUDED.source_type,
                  status = EXCLUDED.status,
                  chunk_count = EXCLUDED.chunk_count,
                  error_msg = EXCLUDED.error_msg,
                  file_path = COALESCE(EXCLUDED.file_path, {}.file_path),
                  domain = EXCLUDED.domain,
                  doc_type = EXCLUDED.doc_type,
                  updated_at = now()""", TABLE_IMPORT_RECORD, TABLE_IMPORT_RECORD);
        jdbcTemplate.update(sql,
                StrUtil.truncateUtf8(fileName, 255),
                fileHash,
                sourceType.name().toLowerCase(Locale.ROOT),
                status,
                chunkCount,
                errorMsg,
                filePath,
                meta.domain(),
                meta.docType());
    }
```

- [ ] **Step 7: 跑测试确认通过**

Run: `./mvnw -Dtest=PgVectorRepositoryTest test`
Expected: 全部通过（含新增 3 个用例）。

- [ ] **Step 8: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepository.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepositoryTest.java
git commit -m "feat(rag): pgvector 文档标签与过滤"
```

---

### Task 4: ES mapping、写入与回填

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/store/EsDocumentStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/store/EsDocumentStoreTest.java`

**Interfaces:**
- Produces:
  - `saveChunks(String, SourceType, String, List<ChunkWithVector>, DocMetadata)`
  - `updateMetadata(String fileHash, DocMetadata metadata)` 返回 `long`
  - ES 文档字段 `domain`、`doc_type`（keyword）

- [ ] **Step 1: 更新/新增失败测试**

1. `ensureIndexCreatesWhenMissing` 的 props 断言加 `"domain", "doc_type"`，并断言：

```java
        assertThat(props.get("domain").keyword()).isNotNull();
        assertThat(props.get("doc_type").keyword()).isNotNull();
```

2. 新增：

```java
    @SuppressWarnings("unchecked")
    @Test
    void saveChunksWritesMetadataFields() throws IOException {
        stubIndexMissing();
        when(client.bulk(any(BulkRequest.class))).thenReturn(okResponse());

        store.saveChunks("知识库.docx", SourceType.BUILTIN, "abc123",
                List.of(chunk(0, "块0")), new DocMetadata("ai_industry", "report"));

        var captor = ArgumentCaptor.forClass(BulkRequest.class);
        verify(client).bulk(captor.capture());
        var doc = (Map<String, Object>) captor.getValue().operations().get(0).index().document();
        assertThat(doc.get("domain")).isEqualTo("ai_industry");
        assertThat(doc.get("doc_type")).isEqualTo("report");
    }

    @Test
    void updateMetadataUsesUpdateByQueryAndRefresh() throws IOException {
        stubIndexExists();
        var response = mock(co.elastic.clients.elasticsearch.core.UpdateByQueryResponse.class);
        when(response.updated()).thenReturn(3L);
        when(client.updateByQuery(any(co.elastic.clients.elasticsearch.core.UpdateByQueryRequest.class)))
                .thenReturn(response);

        var updated = store.updateMetadata("abc123", new DocMetadata("ai_industry", "report"));

        assertThat(updated).isEqualTo(3L);
        var captor = ArgumentCaptor.forClass(
                co.elastic.clients.elasticsearch.core.UpdateByQueryRequest.class);
        verify(client).updateByQuery(captor.capture());
        var request = captor.getValue();
        assertThat(request.index()).containsExactly("knowledge");
        assertThat(request.refresh()).isTrue();
        assertThat(request.query().term().field()).isEqualTo("file_hash");
        assertThat(request.query().term().value().stringValue()).isEqualTo("abc123");
        assertThat(request.script().inline().source()).contains("ctx._source.domain");
    }
```

3. 现有 `saveChunks(...)` 4 参调用保留（走默认标签），断言文档新增字段时可再加：

```java
        assertThat(doc.get("domain")).isEqualTo("general");
        assertThat(doc.get("doc_type")).isEqualTo("other");
```

- [ ] **Step 2: 跑测试确认失败**

Run: `./mvnw -Dtest=EsDocumentStoreTest test`
Expected: 编译失败。

- [ ] **Step 3: 实现 mapping、写入与回填**

加 import：

```java
import co.elastic.clients.elasticsearch.core.UpdateByQueryResponse;
import co.elastic.clients.json.JsonData;
import com.xtfcg.orchestraresearch.rag.DocMetadata;
```

加字段常量：

```java
    private static final String FIELD_DOMAIN = "domain";
    private static final String FIELD_DOC_TYPE = "doc_type";
```

`ensureIndex()` 的 mapping 加：

```java
                        .properties(FIELD_DOMAIN, p -> p.keyword(k -> k))
                        .properties(FIELD_DOC_TYPE, p -> p.keyword(k -> k))
```

把 `putHeadingMapping()` 改名为 `putSupplementaryMapping()`，内容改为：

```java
    /** 旧索引补 heading/domain/doc_type mapping；已存在时为 no-op。 */
    private void putSupplementaryMapping() throws IOException {
        client.indices().putMapping(PutMappingRequest.of(r -> r
                .index(indexName)
                .properties(FIELD_HEADING, p -> p.text(t -> t))
                .properties(FIELD_DOMAIN, p -> p.keyword(k -> k))
                .properties(FIELD_DOC_TYPE, p -> p.keyword(k -> k))));
    }
```

`ensureIndex()` 中调用点同步改名。

`saveChunks` 改为重载：

```java
    public void saveChunks(String sourceName, SourceType sourceType, String fileHash,
                           List<PgVectorRepository.ChunkWithVector> chunks) throws IOException {
        saveChunks(sourceName, sourceType, fileHash, chunks, DocMetadata.BUILTIN_FALLBACK);
    }

    public void saveChunks(String sourceName, SourceType sourceType, String fileHash,
                           List<PgVectorRepository.ChunkWithVector> chunks,
                           DocMetadata metadata) throws IOException {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        ensureIndex();
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        var operations = new ArrayList<BulkOperation>(chunks.size());
        for (var chunk : chunks) {
            var doc = Map.<String, Object>of(
                    FIELD_TITLE, sourceName,
                    FIELD_CONTENT, chunk.text(),
                    FIELD_HEADING, chunk.heading() == null ? "" : chunk.heading(),
                    FIELD_SOURCE_TYPE, sourceType.name().toLowerCase(Locale.ROOT),
                    FIELD_FILE_HASH, fileHash,
                    FIELD_CHUNK_INDEX, chunk.index(),
                    FIELD_DOMAIN, meta.domain(),
                    FIELD_DOC_TYPE, meta.docType());
            operations.add(BulkOperation.of(o -> o.index(
                    new IndexOperation.Builder<Map<String, Object>>()
                            .index(indexName)
                            .id(fileHash + "_" + chunk.index())
                            .document(doc)
                            .build())));
        }
        BulkResponse response = client.bulk(BulkRequest.of(r -> r.operations(operations)));
        if (response.errors()) {
            long failed = response.items().stream().filter(i -> i.error() != null).count();
            log.warn("ES 批量写入部分失败 index={} total={} failed={}",
                    indexName, chunks.size(), failed);
        } else {
            log.info("ES 批量写入成功 index={} chunks={}", indexName, chunks.size());
        }
    }
```

新增回填：

```java
    /**
     * 只更新标签（update_by_query），不重写整份文档。
     */
    public long updateMetadata(String fileHash, DocMetadata metadata) throws IOException {
        ensureIndex();
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        UpdateByQueryResponse response = client.updateByQuery(u -> u
                .index(indexName)
                .refresh(true)
                .query(q -> q.term(t -> t.field(FIELD_FILE_HASH).value(fileHash)))
                .script(s -> s.inline(i -> i
                        .source("ctx._source.domain = params.domain; ctx._source.doc_type = params.doc_type")
                        .params(Map.of(
                                "domain", JsonData.of(meta.domain()),
                                "doc_type", JsonData.of(meta.docType()))))));
        var updated = response.updated() == null ? 0L : response.updated();
        log.info("ES 标签回填 index={} fileHash={} updated={}", indexName, fileHash, updated);
        return updated;
    }
```

- [ ] **Step 4: 跑测试确认通过**

Run: `./mvnw -Dtest=EsDocumentStoreTest test`
Expected: 全部通过。

- [ ] **Step 5: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/rag/store/EsDocumentStore.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/store/EsDocumentStoreTest.java
git commit -m "feat(rag): ES 文档标签与回填"
```

---

### Task 5: 检索链路过滤透传

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/RagSearchService.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/EsRagSearchService.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRetriever.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRagSearchService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/EsRagSearchServiceTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRetrieverTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRagSearchServiceTest.java`

**Interfaces:**
- Consumes: `SearchFilter`、`RagProperties#getRetrieval()`、`PgVectorRepository#searchSimilar(..., SearchFilter)`
- Produces:
  - `RagSearchService#search(String,int,SearchFilter)`
  - `EsRagSearchService#searchHits(String,int,SearchFilter)`
  - `HybridRetriever#retrieve(String,int,SearchFilter)`
  - `HybridRetriever#retrieveWithRewrite(String,int,SearchFilter,boolean)`

- [ ] **Step 1: 更新测试**

`EsRagSearchServiceTest` 新增：

```java
    @Test
    void searchHitsAddsDomainAndDocTypeFilters() throws IOException {
        stubSearch(List.of(hit("文档A", "内容A", 0.9)));

        service.searchHits("关键词", 5, new SearchFilter("ai_industry", "report"));

        var captor = org.mockito.ArgumentCaptor.forClass(SearchRequest.class);
        org.mockito.Mockito.verify(client).search(captor.capture(), any(Class.class));
        var query = captor.getValue().query();
        assertThat(query.isBool()).isTrue();
        assertThat(query.bool().filter()).hasSize(2);
        assertThat(query.bool().filter().get(0).term().field()).isEqualTo("domain");
        assertThat(query.bool().filter().get(0).term().value().stringValue()).isEqualTo("ai_industry");
        assertThat(query.bool().filter().get(1).term().field()).isEqualTo("doc_type");
    }
```

`HybridRetrieverTest`：

- 所有 `when(repository.searchSimilar(any(), anyInt(), anyDouble()))` 改为
  `when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class)))`。
- 所有 `when(esRagSearchService.searchHits(any(), anyInt()))` 改为
  `when(esRagSearchService.searchHits(any(), anyInt(), any(SearchFilter.class)))`。
- 对应 `verify(...)` 同步加 `any(SearchFilter.class)`。
- 新增：

```java
    @Test
    void filterIsPassedToBothChannels() {
        var filter = new SearchFilter("ai_industry", "report");
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), eq(filter))).thenReturn(List.of());
        when(esRagSearchService.searchHits(eq("查询"), eq(6), eq(filter))).thenReturn(List.of());

        retriever.retrieve("查询", 3, filter);

        verify(repository).searchSimilar(any(), eq(6), anyDouble(), eq(filter));
        verify(esRagSearchService).searchHits(eq("查询"), eq(6), eq(filter));
    }
```

`HybridRagSearchServiceTest`：

- `setUp` 增加 `ragProperties = new RagProperties();`，`service = new HybridRagSearchService(hybridRetriever, ragProperties);`。
- 所有 stub/verify 从 `retrieveWithRewrite(eq("查询"), eq(3))` 改为
  `retrieveWithRewrite(eq("查询"), eq(3), eq(SearchFilter.none()), eq(false))`。
- 新增生产过滤用例：

```java
    @Test
    void searchUsesConfiguredProductionFilter() {
        ragProperties.getRetrieval().setDomain("ai_industry");
        ragProperties.getRetrieval().setDocType("report");
        var filter = new SearchFilter("ai_industry", "report");
        when(hybridRetriever.retrieveWithRewrite("查询", 3, filter, false)).thenReturn(List.of());

        service.search("查询", 3);

        verify(hybridRetriever).retrieveWithRewrite("查询", 3, filter, false);
    }
```

- [ ] **Step 2: 跑测试确认失败**

Run: `./mvnw -Dtest=EsRagSearchServiceTest,HybridRetrieverTest,HybridRagSearchServiceTest test`
Expected: 编译失败。

- [ ] **Step 3: 扩展接口与 ES 通道**

`RagSearchService` 增加：

```java
    /**
     * 带标签过滤的检索。
     */
    List<String> search(String query, int topK, SearchFilter filter);
```

`EsRagSearchService`：

```java
    @Override
    public List<String> search(String query, int topK) {
        return search(query, topK, SearchFilter.none());
    }

    @Override
    public List<String> search(String query, int topK, SearchFilter filter) {
        return searchHits(query, topK, filter).stream()
                .map(h -> HybridRetriever.formatHit(h.title(), h.heading(), h.content()))
                .toList();
    }

    public List<FullTextHit> searchHits(String query, int topK) {
        return searchHits(query, topK, SearchFilter.none());
    }

    public List<FullTextHit> searchHits(String query, int topK, SearchFilter filter) {
        try {
            var safeFilter = filter == null ? SearchFilter.none() : filter;
            var filters = new ArrayList<Query>();
            if (safeFilter.hasDomain()) {
                filters.add(Query.of(q -> q.term(t -> t.field(FIELD_DOMAIN).value(safeFilter.domain()))));
            }
            if (safeFilter.hasDocType()) {
                filters.add(Query.of(q -> q.term(t -> t.field(FIELD_DOC_TYPE).value(safeFilter.docType()))));
            }
            var builder = new SearchRequest.Builder().index(indexName).size(topK);
            if (filters.isEmpty()) {
                builder.query(q -> q.multiMatch(MultiMatchQuery.of(m -> m
                        .fields(List.of(FIELD_TITLE, FIELD_CONTENT, FIELD_HEADING))
                        .query(query))));
            } else {
                builder.query(q -> q.bool(b -> {
                    b.must(m -> m.multiMatch(MultiMatchQuery.of(mm -> mm
                            .fields(List.of(FIELD_TITLE, FIELD_CONTENT, FIELD_HEADING))
                            .query(query))));
                    b.filter(filters);
                    return b;
                }));
            }
            SearchResponse<Map<String, Object>> response =
                    client.search(builder.build(), (Class<Map<String, Object>>) (Class<?>) Map.class);
            // 以下解析逻辑与原实现一致
            List<FullTextHit> results = new ArrayList<>();
            for (var hit : response.hits().hits()) {
                Map<String, Object> source = hit.source();
                if (source == null) {
                    continue;
                }
                var title = source.getOrDefault(FIELD_TITLE, "").toString();
                var content = source.getOrDefault(FIELD_CONTENT, "").toString();
                var heading = source.getOrDefault(FIELD_HEADING, "").toString();
                var fileHash = source.getOrDefault("file_hash", "").toString();
                var chunkIndex = chunkIndexOf(source);
                results.add(new FullTextHit(title, fileHash, chunkIndex, heading, content,
                        hit.score() == null ? 0.0 : hit.score()));
            }
            return results;
        } catch (Exception e) {
            log.warn("知识库检索失败（索引:{}, query:{}），返回空结果: {}", indexName, query, e.getMessage());
            return List.of();
        }
    }
```

加常量与 import：

```java
    private static final String FIELD_DOMAIN = "domain";
    private static final String FIELD_DOC_TYPE = "doc_type";
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
```

`RagSearchService`、`HybridRetriever`、`HybridRagSearchService` 也要加 `import com.xtfcg.orchestraresearch.rag.SearchFilter;`；`HybridRagSearchService` 还要加 `import com.xtfcg.orchestraresearch.rag.config.RagProperties;`。

- [ ] **Step 4: 扩展 HybridRetriever**

```java
    public List<RetrievalHit> retrieve(String query, int topK) {
        return retrieve(query, topK, SearchFilter.none());
    }

    public List<RetrievalHit> retrieve(String query, int topK, SearchFilter filter) {
        if (topK <= 0) {
            return List.of();
        }
        var safeFilter = filter == null ? SearchFilter.none() : filter;
        var hybrid = ragProperties.getHybrid();
        var fetchK = Math.max(1, topK) * Math.max(1, hybrid.getPerChannelMultiplier());
        var k = Math.max(1, hybrid.getRrfK());
        log.debug("混合检索 topK={} fetchK={} domain={} docType={}",
                topK, fetchK, safeFilter.domain(), safeFilter.docType());

        List<PgVectorRepository.VectorHit> vectorHits = List.of();
        if (pgVectorRepository.isAvailable()) {
            try {
                var queryVec = embeddingService.embed(List.of(query)).get(0);
                vectorHits = pgVectorRepository.searchSimilar(
                        queryVec, fetchK, hybrid.getVectorMinScore(), safeFilter);
            } catch (Exception e) {
                log.warn("query 嵌入失败，仅走全文通道: {}", e.getMessage());
            }
        }

        var fullTextHits = esRagSearchService.searchHits(query, fetchK, safeFilter);
        // 以下融合逻辑保持不变
        ...
    }
```

`retrieveWithRewrite` 改为：

```java
    public List<RetrievalHit> retrieveWithRewrite(String query, int topK) {
        return retrieveWithRewrite(query, topK, SearchFilter.none(), false);
    }

    public List<RetrievalHit> retrieveWithRewrite(String query, int topK, boolean forceRewrite) {
        return retrieveWithRewrite(query, topK, SearchFilter.none(), forceRewrite);
    }

    public List<RetrievalHit> retrieveWithRewrite(String query, int topK,
                                                  SearchFilter filter, boolean forceRewrite) {
        if (topK <= 0) {
            return List.of();
        }
        var queries = queryRewriteService.rewrite(query, forceRewrite);
        if (queries.size() <= 1) {
            return retrieve(query, topK, filter);
        }
        var resultLists = queries.stream()
                .map(effective -> retrieve(effective, topK, filter))
                .toList();
        return mergeMultiQuery(resultLists, topK, ragProperties.getHybrid().getRrfK());
    }
```

- [ ] **Step 5: 生产入口使用配置过滤**

`HybridRagSearchService`：

```java
    private final HybridRetriever hybridRetriever;
    private final RagProperties ragProperties;

    public HybridRagSearchService(HybridRetriever hybridRetriever, RagProperties ragProperties) {
        this.hybridRetriever = hybridRetriever;
        this.ragProperties = ragProperties;
    }

    @Override
    public List<String> search(String query, int topK) {
        return search(query, topK, productionFilter());
    }

    @Override
    public List<String> search(String query, int topK, SearchFilter filter) {
        return hybridRetriever.retrieveWithRewrite(query, topK, filter, false).stream()
                .map(h -> HybridRetriever.formatHit(h.title(), h.heading(), h.content()))
                .toList();
    }

    private SearchFilter productionFilter() {
        var retrieval = ragProperties.getRetrieval();
        return new SearchFilter(retrieval.getDomain(), retrieval.getDocType());
    }
```

- [ ] **Step 6: 跑测试确认通过**

Run: `./mvnw -Dtest=EsRagSearchServiceTest,HybridRetrieverTest,HybridRagSearchServiceTest test`
Expected: 全部通过。

- [ ] **Step 7: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/ \
  src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/EsRagSearchServiceTest.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRetrieverTest.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRagSearchServiceTest.java
git commit -m "feat(rag): 检索过滤下推两通道"
```

---

### Task 6: 导入链路与残留重导带标签

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/ImportTask.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeImportService.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/PendingImportRecoverer.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeImportServiceTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/ingest/PendingImportRecovererTest.java`

**Interfaces:**
- Consumes: `DocMetadata`、`PgVectorRepository` 新签名、`EsDocumentStore` 新签名。
- Produces:
  - `KnowledgeImportService#submit(String, byte[], SourceType, DocMetadata)`
  - `KnowledgeImportService#backfillMetadata(String fileName, String fileHash, DocMetadata metadata)`
  - `ImportTask#getMetadata()`

- [ ] **Step 1: 更新测试**

`KnowledgeImportServiceTest`：

- 所有 `verify(repository).insertChunks(eq("new.docx"), eq(SourceType.UPLOAD), eq(HASH), anyList())` 改为末尾加 `any()`。
- 所有 `verify(repository).upsertImportRecord(...)` 改为末尾加第八个 matcher `any()`。
- 所有 `saveChunks` 的 stub 与 verify（例如 `esWriteFailureDoesNotAffectImportResult` 的 `doThrow(...).when(...)`）都改为 5 参，末尾加 `any()`。
- 新增：

```java
    @Test
    void submitWithMetadataWritesTagsThroughPipeline() {
        when(documentLoader.load(any(), anyString())).thenReturn(new DocumentLoader.DocumentContent("内容"));
        when(textChunker.chunk(anyString())).thenReturn(List.of(new TextChunker.TextChunk(0, "块0")));
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(repository.maxSimilarity(any(), eq(HASH))).thenReturn(0.1);

        service.submit("a.md", BYTES, SourceType.BUILTIN,
                new DocMetadata("ai_industry", "report"));

        verify(repository).insertChunks(eq("a.md"), eq(SourceType.BUILTIN), eq(HASH), anyList(),
                eq(new DocMetadata("ai_industry", "report")));
        verify(repository).upsertImportRecord(eq("a.md"), eq(HASH), eq(SourceType.BUILTIN),
                eq(ImportTaskStatus.SUCCESS.name()), eq(1), isNull(), any(),
                eq(new DocMetadata("ai_industry", "report")));
    }

    @Test
    void backfillUpdatesPgAndEs() throws Exception {
        service.backfillMetadata("a.md", HASH, new DocMetadata("ai_industry", "report"));

        verify(repository).updateMetadata(HASH, new DocMetadata("ai_industry", "report"));
        verify(esDocumentStore).updateMetadata(HASH, new DocMetadata("ai_industry", "report"));
    }

    @Test
    void backfillSwallowsEsFailure() throws Exception {
        doThrow(new java.io.IOException("es down")).when(esDocumentStore)
                .updateMetadata(anyString(), any());

        service.backfillMetadata("a.md", HASH, new DocMetadata("ai_industry", "report"));

        verify(repository).updateMetadata(eq(HASH), any());
    }
```

`PendingImportRecovererTest`：

- `record(...)` 辅助方法改为 9 参：

```java
    private static PgVectorRepository.ImportRecord record(String hash, String sourceType, String status, String path) {
        return new PgVectorRepository.ImportRecord("a.docx", hash, sourceType, status, 0, null, path,
                "general", "upload");
    }
```

- `uploadResidueWithFileOnDiskIsReimported` 的 verify 改为：

```java
        verify(importService).submit(eq("a.docx"), captor.capture(), eq(SourceType.UPLOAD),
                eq(new DocMetadata("general", "upload")));
```

- `missingFileIsMarkedFailedWithHint` 与 `successAndBuiltinRecordsAreLeftAlone` 的 `upsertImportRecord` verify 加第 8 个参数 `any()`。

- [ ] **Step 2: 跑测试确认失败**

Run: `./mvnw -Dtest=KnowledgeImportServiceTest,PendingImportRecovererTest test`
Expected: 编译失败。

- [ ] **Step 3: ImportTask 持有标签**

```java
import com.xtfcg.orchestraresearch.rag.DocMetadata;
...
    private final DocMetadata metadata;
...
    public ImportTask(String fileName, String fileHash, SourceType sourceType) {
        this(fileName, fileHash, sourceType, DocMetadata.BUILTIN_FALLBACK);
    }

    public ImportTask(String fileName, String fileHash, SourceType sourceType, DocMetadata metadata) {
        this.fileName = fileName;
        this.fileHash = fileHash;
        this.sourceType = sourceType;
        this.metadata = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
    }
```

`@Getter` 会生成 `getMetadata()`。

- [ ] **Step 4: KnowledgeImportService 全链路带标签**

`submit` 改为重载：

```java
    public ImportTaskResult submit(String fileName, byte[] bytes, SourceType sourceType) {
        return submit(fileName, bytes, sourceType,
                sourceType == SourceType.UPLOAD
                        ? DocMetadata.UPLOAD_DEFAULT
                        : DocMetadata.BUILTIN_FALLBACK);
    }

    public synchronized ImportTaskResult submit(String fileName, byte[] bytes, SourceType sourceType,
                                                DocMetadata metadata) {
        // 原方法体；任务构造与占位记录改为：
        var task = new ImportTask(fileName, hash, sourceType, metadata);
        ...
        repository.upsertImportRecord(fileName, hash, sourceType, ImportTaskStatus.PENDING.name(), 0, null,
                task.getFilePath(), task.getMetadata());
        ...
    }
```

`safeRun` 中：

```java
                repository.insertChunks(task.getFileName(), task.getSourceType(), task.getFileHash(),
                        accepted, task.getMetadata());
...
            repository.upsertImportRecord(task.getFileName(), task.getFileHash(), task.getSourceType(),
                    ImportTaskStatus.SUCCESS.name(), accepted.size(), null, task.getFilePath(),
                    task.getMetadata());
...
                repository.upsertImportRecord(task.getFileName(), task.getFileHash(), task.getSourceType(),
                        ImportTaskStatus.FAILED.name(), 0, StrUtil.truncateUtf8(e.getMessage(), 2000),
                        task.getFilePath(), task.getMetadata());
```

`syncToEs`：

```java
            esDocumentStore.saveChunks(task.getFileName(), task.getSourceType(), task.getFileHash(),
                    accepted, task.getMetadata());
```

`retryUpload`：

```java
            return submit(record.fileName(), Files.readAllBytes(Paths.get(path)),
                    SourceType.UPLOAD, record.metadata());
```

`listImportRecords` 合并记录：

```java
                merged.add(new PgVectorRepository.ImportRecord(
                        record.fileName(), record.fileHash(), record.sourceType(),
                        live.status().name(),
                        live.importedChunks(), record.errorMsg(), record.filePath(),
                        record.domain(), record.docType()));
```

新增回填：

```java
    /**
     * 启动回填：只改标签，不重导、不重新嵌入。ES 失败仅告警，下次启动重试。
     */
    public void backfillMetadata(String fileName, String fileHash, DocMetadata metadata) {
        var meta = metadata == null ? DocMetadata.BUILTIN_FALLBACK : metadata;
        repository.updateMetadata(fileHash, meta);
        try {
            esDocumentStore.updateMetadata(fileHash, meta);
        } catch (Exception e) {
            log.warn("ES 标签回填失败（pgvector 已更新，下次启动重试）file={} hash={}: {}",
                    fileName, fileHash, e.getMessage());
        }
    }
```

- [ ] **Step 5: PendingImportRecoverer 保留标签**

```java
                repository.upsertImportRecord(record.fileName(), record.fileHash(), SourceType.UPLOAD,
                        ImportTaskStatus.FAILED.name(), record.chunkCount(), FILE_MISSING_MSG, null,
                        record.metadata());
...
            importService.submit(record.fileName(), bytes, SourceType.UPLOAD, record.metadata());
```

- [ ] **Step 6: 跑测试确认通过**

Run: `./mvnw -Dtest=KnowledgeImportServiceTest,PendingImportRecovererTest test`
Expected: 全部通过。

- [ ] **Step 7: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/rag/ingest/ImportTask.java \
  src/main/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeImportService.java \
  src/main/java/com/xtfcg/orchestraresearch/rag/ingest/PendingImportRecoverer.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/ingest/KnowledgeImportServiceTest.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/ingest/PendingImportRecovererTest.java
git commit -m "feat(rag): 导入链路与残留重导带标签"
```

---

### Task 7: 内置文档标签回填与启动摘要

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/ingest/BuiltinKnowledgeInitializer.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/ingest/BuiltinKnowledgeInitializerTest.java`

**Interfaces:**
- Consumes: `KnowledgeMetadataLoader`、`KnowledgeImportService#backfillMetadata`、`PgVectorRepository#countDocsByDomain`、`RagProperties#getRetrieval()`
- Produces: 启动时对 SUCCESS 内置文档回填标签；新文档带标签导入。

- [ ] **Step 1: 更新测试**

`BuiltinKnowledgeInitializerTest` 改为：

```java
package com.xtfcg.orchestraresearch.rag.ingest;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class BuiltinKnowledgeInitializerTest {

    private PgVectorRepository repository;
    private KnowledgeImportService importService;
    private KnowledgeMetadataLoader metadataLoader;
    private RagProperties ragProperties;
    private BuiltinKnowledgeInitializer initializer;
    private final List<Runnable> queued = new ArrayList<>();

    @BeforeEach
    void setUp() {
        repository = mock(PgVectorRepository.class);
        importService = mock(KnowledgeImportService.class);
        metadataLoader = mock(KnowledgeMetadataLoader.class);
        ragProperties = new RagProperties();
        when(metadataLoader.load()).thenReturn(new KnowledgeMetadataLoader.MetadataCatalog(
                DocMetadata.BUILTIN_FALLBACK, Map.of()));
        when(repository.countDocsByDomain()).thenReturn(Map.of());
        initializer = new BuiltinKnowledgeInitializer(repository, importService, metadataLoader, ragProperties);

        var executor = mock(ExecutorService.class);
        doAnswer(inv -> {
            queued.add(inv.getArgument(0));
            return null;
        }).when(executor).execute(any(Runnable.class));
        ReflectionTestUtils.setField(initializer, "importExecutor", executor);

        when(repository.isAvailable()).thenReturn(true);
        when(repository.findByHash(anyString())).thenReturn(null);
    }

    @Test
    void unavailableVectorStoreSkipsWholeScan() {
        when(repository.isAvailable()).thenReturn(false);

        initializer.run(null);
        runQueued();

        verify(repository, never()).findByHash(anyString());
        verify(importService, never()).submit(anyString(), any(byte[].class), any(), any());
    }

    @Test
    void successRecordsAreBackfilledNotReimported() throws Exception {
        when(repository.findByHash(anyString())).thenReturn(
                new PgVectorRepository.ImportRecord("x.docx", "hash", "builtin", "SUCCESS", 3, null, null,
                        "general", "other"));

        initializer.run(null);
        runQueued();

        verify(importService, times(builtinDocumentCount()))
                .backfillMetadata(anyString(), anyString(), any(DocMetadata.class));
        verify(importService, never()).submit(anyString(), any(byte[].class), any(), any());
    }

    @Test
    void newDocumentsAreImportedWithResolvedMetadata() throws Exception {
        var metadata = new DocMetadata("ai_industry", "report");
        when(metadataLoader.load()).thenReturn(new KnowledgeMetadataLoader.MetadataCatalog(metadata, Map.of()));

        initializer.run(null);
        runQueued();

        verify(importService, times(builtinDocumentCount()))
                .submit(anyString(), any(byte[].class), eq(SourceType.BUILTIN), eq(metadata));
    }

    private static int builtinDocumentCount() throws Exception {
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath:knowledge-base/**");
        return (int) Arrays.stream(resources)
                .map(Resource::getFilename)
                .filter(Objects::nonNull)
                .filter(name -> !"metadata.yaml".equals(name))
                .filter(name -> {
                    var lower = name.toLowerCase(Locale.ROOT);
                    return lower.endsWith(".docx") || lower.endsWith(".txt")
                            || lower.endsWith(".md") || lower.endsWith(".markdown");
                })
                .count();
    }

    private void runQueued() {
        new ArrayList<>(queued).forEach(Runnable::run);
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `./mvnw -Dtest=BuiltinKnowledgeInitializerTest test`
Expected: 编译失败（构造器/方法签名）。

- [ ] **Step 3: 实现 initializer**

```java
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltinKnowledgeInitializer implements ApplicationRunner {

    private static final String KNOWLEDGE_BASE_LOCATION = "classpath:knowledge-base/**";
    private static final String METADATA_FILE = "metadata.yaml";

    private final PgVectorRepository repository;
    private final KnowledgeImportService importService;
    private final KnowledgeMetadataLoader metadataLoader;
    private final RagProperties ragProperties;

    @jakarta.annotation.Resource(name = VectorStoreConfig.KNOWLEDGE_IMPORT_EXECUTOR)
    private ExecutorService importExecutor;

    @Override
    public void run(ApplicationArguments args) {
        importExecutor.execute(this::scanAndImport);
    }

    private void scanAndImport() {
        if (!repository.isAvailable()) {
            log.warn("pgvector 不可用，跳过内置知识库导入（应用其他功能不受影响）");
            return;
        }
        var resolver = new PathMatchingResourcePatternResolver();
        try {
            var catalog = metadataLoader.load();
            Resource[] resources = resolver.getResources(KNOWLEDGE_BASE_LOCATION);
            for (Resource resource : resources) {
                if (!resource.isReadable()) {
                    continue;
                }
                var fileName = resource.getFilename();
                if (fileName == null) {
                    continue;
                }
                if (fileName.startsWith("~$")) {
                    log.info("跳过办公软件临时锁文件: {}", fileName);
                    continue;
                }
                if (METADATA_FILE.equals(fileName)) {
                    log.info("跳过知识库元数据文件: {}", fileName);
                    continue;
                }
                if (!isSupportedDocument(fileName)) {
                    log.info("跳过不支持的内置文件: {}", fileName);
                    continue;
                }
                var bytes = resource.getContentAsByteArray();
                var hash = DigestUtil.sha256Hex(bytes);
                var metadata = catalog.resolve(fileName);

                var record = repository.findByHash(hash);
                if (record != null && ImportTaskStatus.SUCCESS.name().equals(record.status())) {
                    importService.backfillMetadata(fileName, hash, metadata);
                    log.info("内置文档标签已回填: {} -> {}/{}", fileName,
                            metadata.domain(), metadata.docType());
                    continue;
                }
                log.info("开始导入内置文档: {}", fileName);
                importService.submit(fileName, bytes, SourceType.BUILTIN, metadata);
            }
            logDomainSummary();
        } catch (Exception e) {
            log.warn("内置知识库扫描失败，本轮跳过（下次启动自动重试）: {}", e.getMessage());
        }
    }

    private static boolean isSupportedDocument(String fileName) {
        var lower = fileName.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".docx") || lower.endsWith(".txt")
                || lower.endsWith(".md") || lower.endsWith(".markdown");
    }

    private void logDomainSummary() {
        var counts = repository.countDocsByDomain();
        log.info("知识库域分布（文档数）: {}", counts);
        var domain = ragProperties.getRetrieval().getDomain();
        if (domain != null && !domain.isBlank() && counts.getOrDefault(domain, 0) == 0) {
            log.warn("生产检索域 {} 当前没有文档，请检查 metadata.yaml 或等待导入完成", domain);
        }
    }
}
```

加 import：`com.xtfcg.orchestraresearch.rag.config.RagProperties`。

- [ ] **Step 4: 跑测试确认通过**

Run: `./mvnw -Dtest=BuiltinKnowledgeInitializerTest test`
Expected: 全部通过。

- [ ] **Step 5: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/rag/ingest/BuiltinKnowledgeInitializer.java \
  src/test/java/com/xtfcg/orchestraresearch/rag/ingest/BuiltinKnowledgeInitializerTest.java
git commit -m "feat(rag): 内置文档标签回填与启动摘要"
```

---

### Task 8: 上传与评测接口支持标签

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/controller/KnowledgeController.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/controller/KnowledgeControllerBenchmarkTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/controller/KnowledgeControllerUploadTest.java`（新建）

**Interfaces:**
- Consumes: `DocMetadata.ofOrDefault`、`SearchFilter`、带 filter 的检索方法。
- Produces:
  - `POST /knowledge/upload` 接受 `domain` / `docType`，非法 400。
  - `GET /knowledge/benchmark` 接受 `domain` / `docType`，默认不过滤。

- [ ] **Step 1: 更新/新增测试**

`KnowledgeControllerBenchmarkTest`（记得加 `import com.xtfcg.orchestraresearch.rag.SearchFilter;`）：

- 所有 `controller.benchmark("q", "...", 3)` 改为 `controller.benchmark("q", "...", 3, null, null)`。
- vector 的 stub 改为 4 参 `searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))`。
- es 的 stub 改为 `searchHits("q", 3, SearchFilter.none())`。
- hybrid 的 stub 改为 `retrieve("q", 3, SearchFilter.none())`。
- rewrite 的 stub 改为 `retrieveWithRewrite("q", 3, SearchFilter.none(), true)`。
- 新增：

```java
    @Test
    void benchmarkPassesExplicitFilters() {
        var filter = new SearchFilter("ai_industry", "report");
        when(hybridRetriever.retrieve("q", 3, filter)).thenReturn(
                List.of(new HybridRetriever.RetrievalHit("a.docx", "hash-a", 0, "内容", 0.5)));

        var hits = controller.benchmark("q", "hybrid", 3, "ai_industry", "report");

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_0");
        verify(hybridRetriever).retrieve("q", 3, filter);
    }
```

新建 `KnowledgeControllerUploadTest`：

```java
package com.xtfcg.orchestraresearch.controller;

import com.xtfcg.orchestraresearch.rag.DocMetadata;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.ingest.ImportTaskResult;
import com.xtfcg.orchestraresearch.rag.ingest.ImportTaskStatus;
import com.xtfcg.orchestraresearch.rag.ingest.KnowledgeImportService;
import com.xtfcg.orchestraresearch.rag.retrieval.EsRagSearchService;
import com.xtfcg.orchestraresearch.rag.retrieval.HybridRetriever;
import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeControllerUploadTest {

    private final KnowledgeImportService importService = mock(KnowledgeImportService.class);
    private final KnowledgeController controller = new KnowledgeController(
            importService, mock(RagSearchService.class), mock(HybridRetriever.class),
            mock(PgVectorRepository.class), mock(EsRagSearchService.class),
            mock(EmbeddingService.class), new RagProperties());

    @Test
    void uploadPassesValidatedMetadata() throws Exception {
        var file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("a.md");
        when(file.getBytes()).thenReturn("内容".getBytes(StandardCharsets.UTF_8));
        when(importService.submit(anyString(), any(byte[].class), eq(SourceType.UPLOAD),
                any(DocMetadata.class))).thenReturn(new ImportTaskResult(
                "t", "a.md", "h", SourceType.UPLOAD, ImportTaskStatus.PENDING,
                0, 0, 0, null, 0, false));

        var response = controller.upload(file, "ai_industry", "report");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(importService).submit(eq("a.md"), any(byte[].class), eq(SourceType.UPLOAD),
                eq(new DocMetadata("ai_industry", "report")));
    }

    @Test
    void uploadRejectsInvalidMetadata() {
        var file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("a.md");

        var response = controller.upload(file, "AI Industry", "report");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(importService, never()).submit(anyString(), any(byte[].class), any(), any());
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `./mvnw -Dtest=KnowledgeControllerBenchmarkTest,KnowledgeControllerUploadTest test`
Expected: 编译失败。

- [ ] **Step 3: 实现 upload**

```java
    @PostMapping("/upload")
    public ResponseEntity<ImportTaskResult> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "domain", required = false) String domain,
            @RequestParam(value = "docType", required = false) String docType) {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        var metadata = DocMetadata.ofOrDefault(domain, docType);
        if (!metadata.isValid()) {
            log.warn("上传文档标签非法: domain={} docType={}", domain, docType);
            return ResponseEntity.badRequest().build();
        }
        var fileName = StrUtil.nullToDefault(file.getOriginalFilename(), "unnamed");
        try {
            var result = knowledgeImportService.submit(fileName, file.getBytes(),
                    SourceType.UPLOAD, metadata);
            return result.duplicate() ? ResponseEntity.ok(result)
                    : ResponseEntity.accepted().body(result);
        } catch (Exception e) {
            log.error("上传知识文档处理失败: {}", fileName, e);
            return ResponseEntity.internalServerError().build();
        }
    }
```

- [ ] **Step 4: 实现 benchmark 过滤参数**

```java
    @GetMapping("/benchmark")
    public List<BenchmarkHit> benchmark(@RequestParam("q") String query,
                                        @RequestParam("strategy") String strategy,
                                        @RequestParam(value = "topK", defaultValue = "3") int topK,
                                        @RequestParam(value = "domain", required = false) String domain,
                                        @RequestParam(value = "docType", required = false) String docType) {
        var top = Math.min(Math.max(topK, 1), 20);
        var filter = new SearchFilter(domain, docType);
        if ("vector".equalsIgnoreCase(strategy)) {
            var hits = pgVectorRepository.isAvailable()
                    ? pgVectorRepository.searchSimilar(embeddingService.embed(List.of(query)).get(0), top,
                            ragProperties.getHybrid().getVectorMinScore(), filter)
                    : List.<PgVectorRepository.VectorHit>of();
            return hits.stream().map(h -> new BenchmarkHit(h.fileHash(), h.sourceName(), h.heading(),
                    h.text(), h.score(), HybridRetriever.chunkKey(h.fileHash(), h.chunkIndex()))).toList();
        }
        if ("es".equalsIgnoreCase(strategy)) {
            return esRagSearchService.searchHits(query, top, filter).stream()
                    .map(h -> new BenchmarkHit(h.fileHash(), h.title(), h.heading(), h.content(), h.score(),
                            HybridRetriever.chunkKey(h.fileHash(), h.chunkIndex()))).toList();
        }
        if ("rewrite".equalsIgnoreCase(strategy)) {
            return hybridRetriever.retrieveWithRewrite(query, top, filter, true).stream()
                    .map(h -> new BenchmarkHit(h.fileHash(), h.title(), h.heading(), h.content(), h.score(),
                            h.chunkKey())).toList();
        }
        return hybridRetriever.retrieve(query, top, filter).stream()
                .map(h -> new BenchmarkHit(h.fileHash(), h.title(), h.heading(), h.content(), h.score(),
                        h.chunkKey())).toList();
    }
```

加 import：`com.xtfcg.orchestraresearch.rag.DocMetadata`、`com.xtfcg.orchestraresearch.rag.SearchFilter`。

- [ ] **Step 5: 跑测试确认通过**

Run: `./mvnw -Dtest=KnowledgeControllerBenchmarkTest,KnowledgeControllerUploadTest test`
Expected: 全部通过。

- [ ] **Step 6: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/controller/KnowledgeController.java \
  src/test/java/com/xtfcg/orchestraresearch/controller/KnowledgeControllerBenchmarkTest.java \
  src/test/java/com/xtfcg/orchestraresearch/controller/KnowledgeControllerUploadTest.java
git commit -m "feat(rag): 上传与评测接口支持标签过滤"
```

---

### Task 9: 端到端验收与文档

**Files:**
- Create: `benchmark/p1_4/check_domain_filter.py`
- Modify: `docs/superpowers/P1_4_KB_NOISE.md`
- Modify: `docs/superpowers/NEXT_SESSION_P1_4.md`
- (Memory update, not in repo)

- [ ] **Step 1: 停止应用并跑全部定向单测**

```bash
for pid in $(netstat -ano | grep ':8090' | grep LISTENING | awk '{print $NF}' | sort -u); do taskkill //PID $pid //F; done
./mvnw -Dtest=DocMetadataTest,SearchFilterTest,KnowledgeMetadataLoaderTest,PgVectorRepositoryTest,EsDocumentStoreTest,EsRagSearchServiceTest,HybridRetrieverTest,HybridRagSearchServiceTest,KnowledgeImportServiceTest,PendingImportRecovererTest,BuiltinKnowledgeInitializerTest,KnowledgeControllerBenchmarkTest,KnowledgeControllerUploadTest test
```

Expected: 全部通过。

- [ ] **Step 2: 启动应用并等待导入/回填**

```bash
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m > benchmark/p1_4/app_labels.log 2>&1
```

另开终端等待（或后台 until）：

```bash
until grep -q "Started OrchestraResearchApplication" benchmark/p1_4/app_labels.log; do sleep 1; done
until grep -q "知识库域分布" benchmark/p1_4/app_labels.log; do sleep 1; done
```

当前 legacy 36 块下，`ai_industry` 预期为 **25 篇 / 26 块**（24 篇 md 各 1 块 + `AI_industry_trend_2026.docx` 2 块）。

- [ ] **Step 3: 校验标签分布**

```bash
docker exec orchestra psql -U postgres -d knowledge_db -c \
  "select domain, doc_type, count(distinct file_hash) as docs, count(*) as chunks \
   from knowledge_chunks group by 1,2 order by 1,2;"
```

Expected（文档数）：`ai_industry 25`、`ai_agent 1`、`ai_product 1`、`engineering 1`、`ai_rag 1`、`general/other 1`（存量测试文档走列默认；新上传未带标签才是 `general/upload`）。

ES：

```bash
curl -s http://127.0.0.1:9201/knowledge/_search -H 'Content-Type: application/json' \
  -d '{"size":0,"aggs":{"domains":{"terms":{"field":"domain"}}}}'
```

Expected：`ai_industry` 桶块数最多；存量测试文档（上传通道）不参与内置回填，可能落在 missing 桶，这是预期行为（它的 pgvector 标签为 `general/other`，已排除在生产域外）。

- [ ] **Step 4: 回归基线（不带过滤）**

```bash
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/run_benchmark.py
```

Expected：hybrid `R@3 94.2% / R@5 100% / P@3 36.5% / MRR 0.789 / NDCG 0.824`。

- [ ] **Step 5: 过滤隔离检查**

创建 `benchmark/p1_4/check_domain_filter.py`：

```python
# -*- coding: utf-8 -*-
"""校验 domain 过滤：ai_industry 下 top-5 不出现越域文档。"""
import json
import sys
import urllib.parse
import urllib.request
from pathlib import Path

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
BENCH = Path(__file__).resolve().parents[1]
QUESTIONS = json.loads((BENCH / "benchmark_questions.json").read_text(encoding="utf-8"))["questions"]
CHUNKS = json.loads((BENCH / "kb_chunks.json").read_text(encoding="utf-8"))["chunks"]

# 文档名 -> domain：优先用 /knowledge/imports，失败时回退内置映射
def load_domains():
    try:
        with urllib.request.urlopen(f"{BASE}/knowledge/imports?size=100", timeout=30) as r:
            records = json.loads(r.read().decode("utf-8"))
        return {rec["fileName"]: rec.get("domain", "") for rec in records
                if rec.get("status", "").upper() == "SUCCESS"}
    except Exception:
        return {"AI_industry_trend_2026.docx": "ai_industry"}


def main():
    domains = load_domains()
    hash_to_source = {c["file_hash"]: c["source_name"] for c in CHUNKS}
    golden = [q for q in QUESTIONS
              if all(domains.get(hash_to_source.get(k.rsplit("_", 1)[0]), "") == "ai_industry"
                     for k in q["goldChunks"])]
    leaks = []
    for q in QUESTIONS:
        params = urllib.parse.urlencode({
            "q": q["question"], "strategy": "hybrid", "topK": 5, "domain": "ai_industry"})
        with urllib.request.urlopen(f"{BASE}/knowledge/benchmark?{params}", timeout=60) as r:
            hits = json.loads(r.read().decode("utf-8"))
        for h in hits:
            source = hash_to_source.get(h["fileHash"])
            if source and domains.get(source) != "ai_industry":
                leaks.append((q["id"], source, domains.get(source)))
    hits_in_golden = 0
    for q in golden:
        params = urllib.parse.urlencode({
            "q": q["question"], "strategy": "hybrid", "topK": 3, "domain": "ai_industry"})
        with urllib.request.urlopen(f"{BASE}/knowledge/benchmark?{params}", timeout=60) as r:
            keys = [h["chunkKey"] for h in json.loads(r.read().decode("utf-8"))]
        if set(keys) & set(q["goldChunks"]):
            hits_in_golden += 1
    print(f"越域命中: {len(leaks)}")
    for leak in leaks[:10]:
        print("  ", leak)
    print(f"AI 产业单域题 top-3 命中: {hits_in_golden}/{len(golden)}")


if __name__ == "__main__":
    main()
```

Run:

```bash
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_4/check_domain_filter.py
```

Expected：`越域命中: 0`；`AI 产业单域题 top-3 命中` 接近全中（允许因题目本身跨域/语义难例少量失败，需人工抽查）。

- [ ] **Step 6: 生产检索隔离**

```bash
curl -s "http://localhost:8090/knowledge/search?q=rag&topK=10"
```

Expected：结果只含 AI 产业文档；不再出现 `tavily_rag_guide.docx`、`ai_research_assistant_product.docx`、`spring_boot_coding_standards.docx`。

- [ ] **Step 7: 更新文档**

在 `docs/superpowers/P1_4_KB_NOISE.md` 追加一节：

```markdown
## 8. 文档标签与检索过滤（已实现）

- `knowledge_chunks` / `knowledge_import_record` / ES 增加 `domain` / `doc_type`。
- 内置文档标签来自 `knowledge-base/metadata.yaml`；上传可选 `domain` / `docType`，默认 `general/upload`。
- 启动回填 SUCCESS 内置文档标签，不重导。
- 生产检索 `xtfcg.rag.retrieval.domain=ai_industry`；`/knowledge/benchmark` 默认不过滤。
- 验收：标签分布符合预期；不带过滤的 52 题基线不变；ai_industry 过滤 top-5 越域 0；生产 `/knowledge/search` 不再返回非 AI 产业文档。
```

更新 `NEXT_SESSION_P1_4.md` 的当前状态与下一项（P1-5 / P2-1），并把提交号补上。

- [ ] **Step 8: 提交文档（先向用户确认）**

```bash
git add benchmark/p1_4/check_domain_filter.py docs/superpowers/P1_4_KB_NOISE.md \
  docs/superpowers/NEXT_SESSION_P1_4.md
git commit -m "docs: P1-4 文档标签与检索过滤验收"
```

---

## Self-Review

**Spec coverage**
- 数据模型：Task 3（pgvector）、Task 4（ES）。
- metadata.yaml 与上传字段：Task 2、Task 8。
- 导入链路带标签：Task 6。
- 启动回填：Task 6（backfillMetadata）、Task 7（initializer 调用）。
- 过滤下推两通道：Task 3、Task 4、Task 5。
- 生产配置与 benchmark 默认不过滤：Task 1、Task 5、Task 8。
- 错误处理：Task 2（metadata 缺失/非法）、Task 6（ES 回填失败）、Task 8（上传 400）。
- 测试与验收：Task 1-8 单测、Task 9 端到端。

**Placeholder scan**：无 TBD/TODO；所有新增/修改代码均给出完整方法体，测试代码可直接落盘。

**Type consistency**
- `DocMetadata` / `SearchFilter` 均在 `rag` 根包。
- `ImportRecord` 9 参构造在 Task 3 定义，Task 6/7 的测试与调用同步使用。
- `insertChunks` 5 参、`upsertImportRecord` 8 参、`saveChunks` 5 参、`searchSimilar` 4 参、`searchHits` 3 参、`retrieve` 3 参、`retrieveWithRewrite` 4 参，前后任务一致。
- `KnowledgeMetadataLoader.MetadataCatalog` 在 Task 2 定义，Task 7 测试使用。

**已知执行注意**
- Task 7 的 `builtinDocumentCount()` 依赖当前 classpath 文档数（29）；新增文档后测试自动适配，无需改期望值。
- Task 9 的等待条件建议以日志 `知识库域分布` 为准，块数阈值只作参考。
- 全部 Task 的提交前按项目约定向用户确认。
