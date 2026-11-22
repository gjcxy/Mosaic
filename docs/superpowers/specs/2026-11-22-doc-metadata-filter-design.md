# 知识库文档 domain/doc_type 标签与检索过滤设计

> 日期：2026-11-22
> 状态：已评审，待实现
> 前置：P1-4 扩库与 `vector-min-score=0.35`（提交 `f9baaa3`）

## 1. 背景与目标

P1-4 扩库后，知识库同时包含生产语料（AI 产业研究）与 benchmark 专用语料（原 5 篇内置文档中的产品/技术/工程文档、测试文档）。这些 benchmark gold 文档不能删除，但不应进入生产检索，否则会挤占 top-k。

本设计给文档增加 `domain` / `doc_type` 元数据，并把过滤下推到 pgvector 与 ES 两个通道；生产检索默认只查 `ai_industry` 域，benchmark 端点默认不加过滤，保持 52 题基线可比。

**验收目标**
- 生产 `/knowledge/search` 与 RagTool 不再返回非 `ai_industry` 文档。
- 不带过滤的 52 题 benchmark 指标保持不变。
- 现有 30 篇文档通过启动回填获得标签，无需重导。

## 2. 非目标

- 多域数组、按用户/租户权限过滤。
- LLM 自动分类或按内容推断标签。
- 每个 domain 拆分独立 ES 索引 / pgvector 分区。
- 前端改造（上传表单字段为可选，旧客户端不受影响）。
- HNSW 过滤召回优化（当前 36 块规模无影响）。

## 3. 数据模型

### 3.1 pgvector

`initSchema` 中追加幂等 DDL（沿用代码管理 schema 的方式，不新增 Flyway）：

```sql
ALTER TABLE knowledge_chunks
  ADD COLUMN IF NOT EXISTS domain VARCHAR(64) NOT NULL DEFAULT 'general';
ALTER TABLE knowledge_chunks
  ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'other';

ALTER TABLE knowledge_import_record
  ADD COLUMN IF NOT EXISTS domain VARCHAR(64) NOT NULL DEFAULT 'general';
ALTER TABLE knowledge_import_record
  ADD COLUMN IF NOT EXISTS doc_type VARCHAR(32) NOT NULL DEFAULT 'other';
```

### 3.2 Elasticsearch

`knowledge` 索引增加两个 `keyword` 字段：

```
domain    keyword
doc_type  keyword
```

`ensureIndex()` 创建索引时写入 mapping；已存在的索引用 `putMapping` 幂等补字段（与现有 `heading` 补字段合并为一个 `putSupplementaryMapping()`）。

## 4. 标签来源

### 4.1 内置文档：`knowledge-base/metadata.yaml`

```yaml
defaults:
  domain: ai_industry
  doc_type: report

files:
  AI_industry_trend_2026.docx:        {domain: ai_industry, doc_type: report}
  agent_research_paper.docx:          {domain: ai_agent,     doc_type: paper}
  ai_research_assistant_product.docx: {domain: ai_product,   doc_type: product}
  spring_boot_coding_standards.docx:  {domain: engineering,  doc_type: spec}
  tavily_rag_guide.docx:              {domain: ai_rag,       doc_type: guide}
```

- 24 篇 AI 产业 md 使用 `defaults`，无需逐条列出。
- `files` 按文件名匹配（不含路径）；当前知识库目录是平铺结构。
- 测试文档 `es_dual_write_test.md` 走上传通道，按上传默认 `general/upload` 处理，不写入本文件。
- `metadata.yaml` 自身在扫描时跳过；同时跳过非 `.docx/.txt/.md/.markdown` 文件，避免把 sidecar 当文档导入。
- 文件缺失或解析失败：WARN，所有内置文档回退 `general/other`（生产域查不到，启动摘要告警），不阻断启动。
- 单文件标签格式非法：该文件回退 `general/other` 并 WARN。

### 4.2 上传文档：表单字段

`POST /knowledge/upload` 新增可选字段：

```
domain   可选，默认 general
docType  可选，默认 upload
```

- 未传时使用 `general/upload`，不会进入 `ai_industry` 生产检索。
- 格式非法返回 400；字段长度与列定义一致（domain ≤64，doc_type ≤32）。
- 既有客户端不传字段，行为安全（文档默认不进生产域）。

### 4.3 标签值约定

- 小写字符串，格式 `[a-z0-9][a-z0-9_-]*`；domain 最长 64，doc_type 最长 32。
- 不引入 Java 枚举；格式校验在加载/上传时完成，语义值由 metadata.yaml 与配置共同约定。

### 4.4 DocMetadata

新增 `com.xtfcg.orchestraresearch.rag.DocMetadata`：

```java
public record DocMetadata(String domain, String docType) {
    public static final DocMetadata UPLOAD_DEFAULT  = new DocMetadata("general", "upload");
    public static final DocMetadata BUILTIN_FALLBACK = new DocMetadata("general", "other");
    public boolean isValid();
    public static DocMetadata ofOrDefault(String domain, String docType); // 空字段逐项回退 UPLOAD_DEFAULT
}
```

## 5. 导入与回填

### 5.1 导入链路

- `KnowledgeImportService.submit` 增加 `DocMetadata` 参数；保留 3 参重载：`UPLOAD` 用 `UPLOAD_DEFAULT`，其余用 `BUILTIN_FALLBACK`。
- `ImportTask` 持有 `DocMetadata`；`PendingImportRecoverer` 从 `ImportRecord` 读取并原样重导。
- `insertChunks(...)`、`upsertImportRecord(...)`、`EsDocumentStore.saveChunks(...)` 增加标签参数并写入。
- `ImportRecord` 增加 `domain` / `docType` 字段，`/knowledge/imports` 自动透出；`ImportTaskResult` 不变。

### 5.2 启动回填

`BuiltinKnowledgeInitializer`：

1. 启动时加载 `metadata.yaml`（`KnowledgeMetadataLoader`，`rag.ingest` 包）。
2. 扫描 `classpath:knowledge-base/**`，跳过 `metadata.yaml` 与不支持的扩展名。
3. 对每个资源计算 SHA-256，解析 `DocMetadata`。
4. 若已有 SUCCESS 记录：调用 `KnowledgeImportService.backfillMetadata(fileName, hash, metadata)`，只更新标签，不重导、不重新嵌入。
5. 否则带标签走正常导入流水线。

`backfillMetadata` 行为（幂等，每次启动都执行）：

- `PgVectorRepository.updateMetadata(hash, metadata)`：更新 `knowledge_chunks` 与 `knowledge_import_record` 两表。
- `EsDocumentStore.updateMetadata(hash, metadata)`：`update_by_query`（term `file_hash`）+ `refresh(true)`；失败仅 WARN，下次启动重试。
- 回填完成后输出各 domain 文档数摘要；若配置的生产域为 0，打 WARN。

上传文档不参与内置回填；其标签在导入时写入，失败重导由 `PendingImportRecoverer` 从记录恢复。

## 6. 检索过滤

### 6.1 SearchFilter

新增 `com.xtfcg.orchestraresearch.rag.SearchFilter`（放 `rag` 根包，避免 `rag.store` 与 `rag.retrieval` 相互依赖）：

```java
public record SearchFilter(String domain, String docType) {
    public static SearchFilter none();
    public boolean hasDomain();
    public boolean hasDocType();
}
```

空白字符串按“不过滤”处理。

### 6.2 两通道下推

- `PgVectorRepository.searchSimilar(query, topK, minScore, filter)`：
  - 动态 WHERE：`1 - (embedding <=> ?::vector) >= ? [AND domain = ?] [AND doc_type = ?]`；
  - 保留 3 参重载，委托 `SearchFilter.none()`。
- `EsRagSearchService.searchHits(query, topK, filter)`：
  - `bool.must(multiMatch)` + 可选 `filter.term(domain)` / `filter.term(doc_type)`；
  - 保留 2 参重载，委托 `SearchFilter.none()`。
- `HybridRetriever`：
  - `retrieve(query, topK)` → `retrieve(query, topK, SearchFilter.none())`；
  - 新增 `retrieve(query, topK, filter)`；
  - 新增 `retrieveWithRewrite(query, topK, filter, forceRewrite)`；现有 2/3 参重载委托 `none()`。
  - RRF、去重、rerank 逻辑不变。

### 6.3 生产入口

- `RagSearchService` 增加 `search(query, topK, SearchFilter filter)`；`HybridRagSearchService` 与 `EsRagSearchService` 实现。
- `HybridRagSearchService`（@Primary）从 `RagProperties.retrieval` 构造 filter，`search(query, topK)` 使用生产 filter。
- `RagTool` 与 `ResearcherNode.prebuildKnowledgeContext` 签名不变，自动继承生产过滤。
- `/knowledge/search` 调试端点同样按生产 filter 返回。
- `/knowledge/benchmark` 直接调用 `HybridRetriever` 的显式 filter 重载；不传 filter 时全库检索，保持基线。

### 6.4 配置

`RagProperties` 增加嵌套 `Retrieval`：

```yaml
xtfcg:
  rag:
    retrieval:
      domain: ai_industry   # 空字符串 = 不过滤
      doc-type: ""          # 空字符串 = 不按类型过滤
```

- 代码默认均为空（向后兼容；单测不受影响）。
- `application.yaml` 设 `domain: ai_industry`，即生产默认只查 AI 产业域。

## 7. 接口变更

| 接口 | 变更 |
|---|---|
| `POST /knowledge/upload` | 新增可选 `domain` / `docType`；非法返回 400 |
| `GET /knowledge/benchmark` | 新增可选 `domain` / `docType`，透传三策略；不传保持全库 |
| `GET /knowledge/imports` | `ImportRecord` 增加 domain/docType |
| `GET /knowledge/search` | 行为变为按生产 filter 过滤（签名不变） |

## 8. 错误处理

- metadata.yaml 缺失/非法：WARN + `BUILTIN_FALLBACK`，不阻断启动。
- 上传标签非法：400，不落库。
- ES 回填失败：WARN；pgvector 是事实源，下次启动重试。
- 生产域无文档：启动摘要 WARN，提示检查 metadata.yaml 或等待导入完成。
- pgvector 不可用：沿用现有降级（知识导入整体跳过）。

## 9. 兼容性与迁移

- 不 wipe、不重导：新增列有默认值，启动回填更新存量标签。
- 文件 hash 与块序号不变，题库 `goldChunks` 不受影响。
- 不带参数的 benchmark 指标必须与当前基线一致（hybrid 94.2% / 36.5% / 0.789 / 0.824）。
- 生产行为变化：`/knowledge/search` 默认不再返回非 `ai_industry` 文档；把 `retrieval.domain` 置空可恢复全库。

## 10. 测试

**新增**
- `KnowledgeMetadataLoaderTest`：默认值、按文件覆盖、缺文件、非法标签、跳过 metadata.yaml。

**更新**
- `BuiltinKnowledgeInitializerTest`：带标签导入、SUCCESS 走回填、metadata.yaml 跳过。
- `KnowledgeImportServiceTest`：标签写入、3 参重载默认值、回填调用。
- `PendingImportRecovererTest`：标签从记录恢复。
- `HybridRetrieverTest`：filter 传给两通道；none 时行为不变；rewrite 路径透传。
- `HybridRagSearchServiceTest`：生产 filter 来自配置。
- `EsRagSearchServiceTest`：filter 条件；none 时不加 filter。
- `EsDocumentStoreTest`：mapping、写入标签、回填 update_by_query。
- `PgVectorRepositoryTest`：动态 WHERE、updateMetadata、countByDomain。
- `KnowledgeControllerBenchmarkTest`：可选 filter 参数透传；不传保持原行为。

**验收**
1. 启动后标签分布：`ai_industry/report 25`、`ai_agent/paper 1`、`ai_product/product 1`、`engineering/spec 1`、`ai_rag/guide 1`、`general/other 1`（存量测试文档走上传通道、不参与内置回填，保持列默认；新上传未带标签才写入 `general/upload`）。
2. 不带过滤的 52 题 benchmark 与 P1-4 基线一致。
3. `domain=ai_industry` 下逐题检查 top-5 无越域文档；gold 仅含 `AI_industry_trend_2026.docx` 的单域题仍可命中（跨域题不纳入本项）。
4. 生产 `/knowledge/search?q=rag` 不再返回 Tavily / 产品 / Spring 文档。
5. 上传：带 `domain=ai_industry` 可检索；不带给 `general/upload`，生产不可见。

## 11. 实施清单

| 文件 | 改动 |
|---|---|
| `rag/DocMetadata.java` | 新增 record 与默认值/校验 |
| `rag/SearchFilter.java` | 新增 record |
| `rag/ingest/KnowledgeMetadataLoader.java` | 新增 metadata.yaml 加载器 |
| `rag/config/RagProperties.java` | 新增 `Retrieval` 嵌套配置 |
| `rag/store/PgVectorRepository.java` | DDL、插入列、过滤 WHERE、updateMetadata、countByDomain、ImportRecord/查询更新 |
| `rag/store/EsDocumentStore.java` | mapping、写入标签、updateMetadata |
| `rag/retrieval/EsRagSearchService.java` | 带 filter 的 searchHits/search |
| `rag/retrieval/HybridRetriever.java` | 带 filter 的重载 |
| `rag/retrieval/RagSearchService.java` | 新增带 filter 的方法 |
| `rag/retrieval/HybridRagSearchService.java` | 生产 filter |
| `rag/ingest/KnowledgeImportService.java` | submit/任务/写入/回填 |
| `rag/ingest/BuiltinKnowledgeInitializer.java` | 元数据解析、跳过 sidecar、回填 |
| `rag/ingest/PendingImportRecoverer.java` | 标签恢复 |
| `controller/KnowledgeController.java` | upload/benchmark 可选参数 |
| `src/main/resources/knowledge-base/metadata.yaml` | 新增 |
| `src/main/resources/application.yaml` | `retrieval.domain: ai_industry` |

## 12. 风险与后续

- 标签误配会把文档挡在生产域外：启动摘要 + benchmark 显式 filter 便于排查。
- HNSW + WHERE 过滤在语料很大时可能召回不足；扩到千级以上再评估 `hnsw.iterative_scan`。
- ES 回填失败的文档在下一次启动前不会被全文通道命中；pgvector 通道不受影响。
- 后续若要支持多域/任务级过滤，可把 `SearchFilter` 扩展到客户端字段，无需改存储模型。
