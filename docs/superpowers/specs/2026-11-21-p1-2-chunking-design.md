# P1-2 分块策略优化设计（2026-11-21）

> 分支：`refactor/memory-api-packages`（未 push）
> 目标：在保留 legacy 分块与回退开关的前提下，引入 Markdown 结构感知的递归分块、`heading` 元数据与嵌入前缀，并通过 52 题基准验证文档级指标不回退。

## 1. 背景与结论

当前 `TextChunker` 按中文句末标点/换行切句后贪心聚合到 800 字符，回退 100 字符重叠。实测问题：

- 标题常与正文粘在同一行（如 `…提升 3-5 倍。## 2. 核心功能模块`），标题无法作为结构边界；
- 重叠按字符硬截，块首出现 `究主题` 这类半句；
- 标题、表格、代码块可能被切断，块元数据只有 `source_name`，无法定位章节。

现有基线（52 题，块级 gold，12 块）：hybrid R@3 98.1% / R@5 100% / P@3 39.1% / MRR 0.845 / NDCG 0.880。

## 2. 目标与非目标

**目标**

1. 结构感知：识别 Markdown 标题、代码围栏、表格、列表；标题成为硬边界。
2. 递归切分：章节内按块贪心装填，超长块按表格行/列表项/句子/硬切逐级下降。
3. 块元数据：新增 `heading`（标题路径）；`source` 复用现有 `source_name`；本轮不做 `page`（docx/txt/md 无可靠页码）。
4. 嵌入增强：向量嵌入文本 = `heading + "\n" + content`，`content` 保持原样。
5. 开关可回退：`structured-enabled=false` 时输出与现状逐字节一致。
6. 基准验证：重导知识库后更新 `benchmark/kb_chunks.json` 与 `goldChunks`，重跑 52 题。

**非目标**

- 不引入第三方拆分器；
- 不做父子双层（parent-child）索引；
- 不调分块大小/overlap 默认值（保持 800/100）；
- 不新增生产管理接口；重导仅用 `benchmark/p1_2/` 辅助脚本。

## 3. 配置

```yaml
xtfcg:
  rag:
    chunking:
      structured-enabled: false   # A/B 通过后再改 true
      heading-in-embedding: true  # 嵌入文本拼标题路径
```

`RagProperties` 新增 `Chunking` 内部类，默认值同上。

## 4. 组件与数据流

```
DocumentLoader 文本
  → TextChunker.chunk(text)                  # legacy | structured 分支
  → TextChunk{index, text, heading}
  → KnowledgeImportService: embeddingText = heading + "\n" + text
  → pgvector(content, heading, vector) + ES(title, content, heading)
  → HybridRetriever.RetrievalHit(..., heading)
  → RagTool / /knowledge/search 输出 [文档] + [章节] + 正文
```

- `TextChunker` 保持唯一入口；新增同包 `StructuredChunker` 承担解析与切分。
- `TextChunk` record 增加 `heading`；legacy 分支写空串。
- `PgVectorRepository.ChunkWithVector` 增加 `heading` 与 `embeddingText`（或由导入服务传入嵌入文本）。
- 检索命中链路：`VectorHit`、`FullTextHit`、`RrfEntry`、`RetrievalHit`、`BenchmarkHit` 均增加 `heading`。
- `HybridRetriever.formatHit` 增加带 heading 的重载；heading 为空时保持旧格式。

## 5. 结构化分块算法

### 5.1 预处理

1. `\r\n|\r → \n`，清理行尾空白。
2. 代码围栏外，在 `#{1,6}\s` 前插入换行，拆分行内标题；围栏内不处理。
3. **未闭合围栏降级**：围栏标记数为奇数（docx 解析常见）时整篇放弃围栏保护，按普通文本解析，避免后续标题被当成代码；孤立的 ``` 标记行直接丢弃。
4. 只有 `###` 没有标题的空标题丢弃。

### 5.2 块解析（逐行，维护 fence 状态）

| 块类型 | 识别规则 | 备注 |
|---|---|---|
| Heading | `^#{1,6}\s+(.+)$` | 按级别维护标题栈 |
| FenceBlock | 以 ` ``` ` 开始/结束 | 内部不解析 |
| TableBlock | 连续 `|` 开头行 | 超长按行拆、重复表头 |
| ListBlock | 连续 `- / * / + / N.` 开头行 | 超长按项拆 |
| ParagraphBlock | 其余连续非空行 | 超长按句拆 |

空行作为块分隔；fence/table/list 内部空行不拆块。

### 5.3 章节树

- 标题栈按级别弹栈/入栈，生成路径：`# 文档标题 > ## 2. 核心功能模块 > ### 2.2 多源数据采集`。
- 文档标题取第一个 level-1 标题；无标题文档路径为空。

### 5.4 切分与装填

1. 叶子章节正文 ≤ `chunkSize` → 单块。
2. 超长章节按块贪心装填；放不下的单块递归下降：
   - 表格：按行拆并重复表头；单行超长硬切；
   - 列表：按列表项拆；单项超长按句子拆；
   - 段落：按中文句末标点拆；单句超长硬切。
3. 兄弟小节合并：同一父路径下连续叶子小节，合并后 ≤ `chunkSize` 才合并；有子章节的父节点不参与。合并块 heading 取第一个小节路径，正文保留后续标题行。
4. 重叠：仅同一章节内相邻块；从上一块尾部按整句回退，总量 ≤ `overlap`；跨章节不重叠。

### 5.5 不变量

- 每块 `text.length() ≤ chunkSize`（含标题行与重叠）。
- `index` 从 0 连续递增。
- legacy 分支输出与改动前逐字节一致。

## 6. 存储与检索改造

**pgvector**

- `initSchema`：`ALTER TABLE knowledge_chunks ADD COLUMN IF NOT EXISTS heading VARCHAR(512)`。
- `insertChunks` 写入 heading；`searchSimilar` 查询 heading；旧行为 null。

**Elasticsearch**

- `EsDocumentStore`：mapping 增加 `heading`（text）；`saveChunks` 写入；`ensureIndex` 对已存在索引补 `putMapping`。
- `EsRagSearchService`：`multiMatch` 字段扩为 `title/content/heading`（同权重）；`FullTextHit` 增加 heading。

**输出格式**

- heading 非空：`[文档] 标题\n[章节] 路径\n正文`。
- heading 为空：保持 `[文档] 标题\n正文`。

## 7. A/B 方法与验收

### 7.1 基线与重导

1. legacy 基线已存档：`benchmark/p1_2/baseline_legacy_result.*`、`benchmark/p1_2/kb_chunks_before.json`（12 块）。
2. `benchmark/p1_2/reimport.py`：停应用 → 清空 `knowledge_chunks` / 成功导入记录 → 删除 ES `knowledge` 索引 → 重启应用触发 5 篇内置文档重导 → 重传测试文档。
3. `benchmark/p1_2/export_kb_chunks.py`：从 ES 导出新 `benchmark/kb_chunks.json`（保持原格式）。
4. `benchmark/p1_2/remap_gold.py`：备份原题库；按同文档内**字符 3-gram 覆盖率** `|new∩old| / |old|` 映射旧 `goldChunks`——取覆盖率 ≥3% 的前 3 块；若全部低于阈值则取最佳单块。取 3% 低阈值是为了保留旧大块被拆小后、答案所在的小块。输出低置信清单（最佳覆盖率 <50%），人工复核；`python -I benchmark/validate_questions.py` 校验。
5. 重跑 `benchmark/run_benchmark.py`，结果存 `structured_result.*`。

### 7.2 指标

- **主指标：文档级**（跨分块可比）：将命中 `chunkKey` 经快照映射回 `source_name`，**按首次出现去重文档**后，按题目 `gold` 文档计算 R@3/R@5/P@3/MRR@5/NDCG@5，避免同一文档多块重复计分。
- **辅助指标：块级**：按重映射后的 `goldChunks` 计算；作为新基线，不与旧块级数字直接比较。
- 记录块数、块长分布、重导耗时、低置信映射数量。

### 7.3 验收

- 主指标 hybrid 文档级：Recall@3 ≥ 98.1%，NDCG@5 ≥ 0.880，MRR@5 ≥ 0.845；P@3 作为加分项。
- 通过 → `application.yaml` 将 `structured-enabled` 改为 `true`，同步 README 与 P1-2 报告。
- 不通过 → 默认保持 `false`，保留代码/开关/测试/快照，记录原因（同 P1-1/P1-3 惯例）。
- 单测要求：legacy 输出不变；structured 覆盖行内标题、代码块、表格、超长段落、整句 overlap、无标题文档。

## 8. 风险

| 风险 | 缓解 |
|---|---|
| 块变多、块变小，块级指标不可直接比较 | 以文档级指标为主；块级只报告新基线 |
| goldChunks 重映射错位 | 覆盖度阈值 + 低置信清单人工复核 + validate 脚本 |
| ES 旧索引缺 heading mapping | `ensureIndex` 补 `putMapping`；A/B 重导前删除索引 |
| 结构化解析把 YAML `#` 注释当标题 | fence 状态内不解析；单测覆盖 |
| 默认开启后无法回退 | 开关默认 false，代码保留 legacy 分支；重导脚本可回滚 |

## 9. 交付与提交

- 代码：`StructuredChunker`、`TextChunker` 开关、heading 全链路、定向单测。
- 评测：`benchmark/p1_2/` 脚本与结果。
- 文档：`docs/superpowers/P1_2_CHUNKING.md`；结束后更新 `NEXT_SESSION_P1_2.md` 与进度记忆。
- 所有提交先经用户确认，不自行 commit/push。
