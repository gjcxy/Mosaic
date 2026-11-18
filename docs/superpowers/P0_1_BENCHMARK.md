# P0-1 检索基准扩展报告（2026-11-18）

> 目标：把检索基准从 18 题文档级 gold 扩到 50-80 题，增加块级 gold、Precision@3、MRR@5，并输出分题型/分难例指标。
> 代码：`refactor/memory-api-packages`；后端 chunkKey 已实现并有单测。
> 结论：**题库 52 题、块级 gold、三策略四指标全部落地；总体/分层/逐题指标可复现，验收通过。**

---

## 一、题库

| 项 | 数值 |
|---|---:|
| 总题数 | 52（原 18 题保留 + 新增 34 题） |
| fact | 10 |
| concept | 10 |
| keyword | 11 |
| semantic | 11 |
| cross | 10 |
| paraphrase 难例 | 11 |
| multi_hop 难例 | 12 |
| time 难例 | 11 |
| negation 难例 | 5 |

- 每题包含：`id/question/gold/goldChunks/type/hardCase`。
- `goldChunks` 使用 `fileHash_chunkIndex`，与 ES 文档 `_id` 一致；快照见 `benchmark/kb_chunks.json`（12 块）。
- 题库校验：`benchmark/validate_questions.py`，强制题量、题型、难例、gold 文档与块键归属。
- 为制造区分度，额外加入两题：`K11`（论文页码范围，vector 掉队）与 `S11`（口语化 Tavily 成本问题，ES 掉队）。
- 非全策略命中题（至少一个策略未 Recall@3 命中）：**6 道**：F9、F10、C2、K3、K11、S11。

## 二、块级标识

- `PgVectorRepository.VectorHit` 增加 `chunkIndex`（SQL 选取 `chunk_index`）。
- `EsRagSearchService.FullTextHit` 增加 `chunkIndex`（读取 ES 源字段）。
- `HybridRetriever.RetrievalHit` 存 `chunkIndex`，由 `chunkKey()` 派生 `fileHash_chunkIndex`，避免冗余字符串参数（按 HELP.md 参数清单）。
- `/knowledge/benchmark` 三策略响应新增 `chunkKey`。
- 定向单测 18 个全部通过（含新增 `KnowledgeControllerBenchmarkTest`）。

## 三、指标定义

- **块级 Recall@k**：top-k 命中任一 `goldChunks` 即 1。
- **Precision@3**：top-3 中命中 `goldChunks` 的数量 / 3（固定分母）。
- **MRR@5**：首个命中 `goldChunks` 的名次倒数；未命中为 0。
- 分题型、分难例分别聚合；非全策略命中数按“至少一个策略未命中 Recall@3”统计。

## 四、总体结果

| 策略 | Recall@3 | Recall@5 | Precision@3 | MRR@5 |
|---|---:|---:|---:|---:|
| hybrid（RRF） | 98.1% | 98.1% | 39.1% | 0.840 |
| vector（纯向量） | 94.2% | 96.2% | 37.8% | 0.806 |
| es（纯全文） | 94.2% | 100.0% | 37.2% | 0.888 |

- hybrid 的 Recall@3 最高；es 的 Recall@5 与 MRR 最高；三者 Precision@3 均在 37%-39%，说明 top-3 中仍有大量非 gold 块，P0-2/P1-3 有优化空间。

## 五、分题型（Recall@3 / Precision@3 / MRR@5）

| 题型 | hybrid | vector | es |
|---|---|---|---|
| fact | 100.0% / 33.3% / 0.833 | 100.0% / 36.7% / 0.900 | 80.0% / 26.7% / 0.845 |
| concept | 100.0% / 33.3% / 0.900 | 90.0% / 30.0% / 0.875 | 100.0% / 33.3% / 0.900 |
| keyword | 90.9% / 30.3% / 0.773 | 81.8% / 27.3% / 0.621 | 100.0% / 33.3% / 0.955 |
| semantic | 100.0% / 36.4% / 0.818 | 100.0% / 36.4% / 0.818 | 90.9% / 33.3% / 0.841 |
| cross | 100.0% / 63.3% / 0.883 | 100.0% / 60.0% / 0.833 | 100.0% / 60.0% / 0.900 |

## 六、分难例（Recall@3 / Precision@3 / MRR@5）

| 难例 | hybrid | vector | es |
|---|---|---|---|
| paraphrase | 100.0% / 36.4% / 0.818 | 100.0% / 36.4% / 0.818 | 90.9% / 33.3% / 0.841 |
| multi_hop | 100.0% / 61.1% / 0.819 | 100.0% / 58.3% / 0.778 | 100.0% / 58.3% / 0.875 |
| time | 100.0% / 45.5% / 1.000 | 100.0% / 45.5% / 1.000 | 100.0% / 42.4% / 1.000 |
| negation | 100.0% / 33.3% / 0.567 | 100.0% / 40.0% / 0.700 | 60.0% / 20.0% / 0.690 |

- 否定/排除题上 ES Recall@3 仅 60%，hybrid/vector 均 100%，说明关键词通道对否定语义不稳定；hybrid 能补位。
- keyword 题上 vector 明显弱于 ES（81.8% vs 100%），符合“独特术语全文占优”的预期。
- time 难例三策略 MRR 均为 1.000，时间限定未构成当前主要难点。

## 七、可复现性

- 连续 3 次运行：总体、分题型、分难例、逐题指标完全一致。
- 原始命中明细存在 4 处同分顺序差异；其中 K11 的 hybrid 第 5 名非 gold 命中出现边界平局差异（不影响 Recall/Precision/MRR）。
- 结论：**指标可复现；原始 top-5 的同分顺序允许差异**，已在报告中注明。

## 八、验收

| 验收项 | 结果 |
|---|---|
| 题量 50-80 | ✅ 52 |
| 5 类题型每类 ≥10 | ✅ fact 10 / concept 10 / keyword 11 / semantic 11 / cross 10 |
| 四类难例各 ≥5 | ✅ paraphrase 11 / multi_hop 12 / time 11 / negation 5 |
| 块级 gold 100% | ✅ 校验脚本通过 |
| Recall@3/5 + Precision@3 + MRR@5 | ✅ |
| 分题型/分难例指标 | ✅ |
| 非全策略命中 ≥5 | ✅ 6 道 |
| 两次运行指标一致 | ✅ 指标一致；仅同分顺序/边界平局差异 |
| 指标不再全 100% | ✅ hybrid R@3 98.1%，vector/es 94.2% |

## 九、后续建议

1. **P0-2 候选池**：当前 top-3 Precision 仅 37%-39%，扩大候选池后必须配 P1-3 Rerank，否则上下文质量下降。
2. **P0-3 Query 规则**：keyword/negation 的通道差异明显，Query 改写与否定语义处理值得优先验证。
3. **P1-4 KB 噪声**：本次题库仍基于 12 块小知识库，噪声文档在 retrieval 中仍会出现；扩充语料后再复测 Precision。
4. **可复现性增强（可选）**：给 ES 查询增加稳定的二级排序（如 `chunk_index`），消除 top-5 边界平局差异。

## 十、产物

| 文件 | 说明 |
|---|---|
| `benchmark/benchmark_questions.json` | 52 题题库 |
| `benchmark/kb_chunks.json` | 12 块知识库快照 |
| `benchmark/validate_questions.py` | 题库校验 |
| `benchmark/metrics.py` / `test_metrics.py` | 指标与单测 |
| `benchmark/run_benchmark.py` | 评测脚本 |
| `benchmark/benchmark_result.md` / `.json` | 评测结果 |
| `docs/superpowers/plans/2026-11-18-p0-1-benchmark-expansion.md` | 实施计划 |
