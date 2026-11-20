# P0-2 召回候选池扩大报告（2026-11-20）

> 目标：`xtfcg.rag.hybrid.per-channel-multiplier` 2 → 4-6，topK=5 时每通道预取 20-30 条。
> 变更：配置 2 → 4（fetchK=20）；`HybridRetriever` 补一条 fetchK DEBUG 日志（验收要求，行为无变化）。
> 结论：**Recall@3 持平 98.1%，Recall@5 98.1% → 100%，MRR@5 0.840 → 0.845，Precision@3 持平；延迟无实质变化。难例 Recall@3 在基线已全部 100%，"+5pp"门槛无提升空间，如实记为未达成。**

---

## 一、变更内容

| 文件 | 变更 |
|---|---|
| `src/main/resources/application.yaml` | `per-channel-multiplier: 2` → `4`（topK=5 时每通道预取 20） |
| `src/main/java/.../rag/retrieval/HybridRetriever.java` | 增加 `log.debug("混合检索 topK={} fetchK={}", topK, fetchK)` |

- 未改检索路径、融合逻辑或最终截断；RagTool 仍受 `xtfcg.ai.tools.rag.max-top-k: 5` 约束。
- 选 4 而非 6：当前知识库仅 12 块，fetchK=20 已覆盖全库，6（fetchK=30）在现快照下不可区分。

## 二、环境与基线对齐

- pgvector 容器 `orchestra` :5433（12 块）；ES 8.13.4 :9201（`knowledge` 索引 12 条）；Redis :6379；应用 :8090，`-Xmx1024m`。
- embedding `qwen3.7-text-embedding-flash`（1024 维，DashScope）；agent `qwen3.8-flash`；plan `kimi-k3`。
- 改动前用 multiplier=2 重跑 52 题，结果与 P0-1 已提交基线逐项一致：

| 策略 | Recall@3 | Precision@3 | MRR@5 |
|---|---:|---:|---:|
| hybrid | 98.1% | 39.1% | 0.840 |
| vector | 94.2% | 37.8% | 0.806 |
| es | 94.2% | 37.2% | 0.888 |

非全策略命中题：6（与 P0-1 一致）。

## 三、结果（multiplier=4）

### 3.1 总体

| 策略 | 轮次 | Recall@3 | Recall@5 | Precision@3 | MRR@5 |
|---|---|---:|---:|---:|---:|
| hybrid | 基线 m=2 | 98.1% | 98.1% | 39.1% | 0.840 |
| hybrid | m=4 run1 | 98.1% | **100.0%** | 39.1% | **0.845** |
| hybrid | m=4 run2 | 98.1% | **100.0%** | 39.1% | **0.845** |
| vector | 基线/run1/run2 | 94.2% | 96.2% | 37.8% | 0.806 |
| es | 基线/run1/run2 | 94.2% | 100.0% | 37.2% | 0.888 |

- vector/es 走独立通道，不受 multiplier 影响，结果完全不变（符合预期）。
- hybrid 的全部增量来自 **K3**：gold 块由“top-5 未命中”变为 rank 4 命中；R@5 因此由 51/52 提升到 52/52，MRR +0.25/52 ≈ +0.005。

### 3.2 分难例（hybrid）

| 难例 | Recall@3 基线 → m=4 | Precision@3 基线 → m=4 | MRR@5 基线 → m=4 |
|---|---|---|---|
| paraphrase | 100.0% → 100.0% | 36.4% → 36.4% | 0.818 → 0.818 |
| multi_hop | 100.0% → 100.0% | 61.1% → 61.1% | 0.819 → 0.819 |
| time | 100.0% → 100.0% | 45.5% → 45.5% | 1.000 → 1.000 |
| negation | 100.0% → 100.0% | 33.3% → 33.3% | 0.567 → 0.567 |

- 四类难例的 hybrid Recall@3 在基线已全部 100%，扩大候选池不可能带来 +5pp；该验收门槛在当前题库/知识库上**无提升空间**。
- 真正有 headroom 的指标是 Recall@5 与 MRR，本次各提升 1 题 / 0.005。

### 3.3 分题型（hybrid）

| 题型 | Recall@3 基线 → m=4 | Precision@3 基线 → m=4 | MRR@5 基线 → m=4 |
|---|---|---|---|
| fact | 100.0% → 100.0% | 33.3% → 33.3% | 0.833 → 0.833 |
| concept | 100.0% → 100.0% | 33.3% → 33.3% | 0.900 → 0.900 |
| keyword | 90.9% → 90.9% | 30.3% → 30.3% | 0.773 → **0.795** |
| semantic | 100.0% → 100.0% | 36.4% → 36.4% | 0.818 → 0.818 |
| cross | 100.0% → 100.0% | 63.3% → 63.3% | 0.883 → 0.883 |

### 3.4 逐题变化

- 5 题的 hybrid top-5 **集合**发生变化：F6、C10、K2、K3、S6；另有 2 题仅同分顺序变化（C4、S11）。
- 指标变化仅 K3 一题（R@5 0 → 1，MRR 0 → 0.250），其余题目四项指标完全不变。
- 连续两次运行：总体/分题型/分难例/逐题**指标完全一致**；top-5 同分顺序存在差异（P0-1 已记录的同分平局现象，不影响指标）。

## 四、延迟

hybrid 端点逐题计时（预热 3 题后测 52 题，单位 ms）：

| 配置 | P50 | P95 | 均值 | 最大 |
|---|---:|---:|---:|---:|
| multiplier=2 | 177.2 | 205.3 | 177.1 | 220.0 |
| multiplier=4 run1 | 172.7 | 246.9 | 177.5 | 281.2 |
| multiplier=4 run2 | 164.8 | 197.4 | 167.9 | 229.2 |
| multiplier=4 run3 | 175.4 | 204.6 | 176.2 | 214.6 |

- m=4 三次 P95 中位数 **204.6ms**，相对基线 205.3ms **-0.3%**；最差一次 +20.3%，仍在 ≤30% 门槛内。
- 延迟主要来自 DashScope 远程 embedding；12 块知识库下 fetchK 10 → 20 只多取 2 块，排序开销可忽略。

## 五、验收核对

| # | 标准 | 结果 | 证据 | 判定 |
|---|---|---|---|---|
| 1 | multiplier 4-6，topK=5 时每通道 20-30；日志打印 fetchK | `fetchK=20` | 应用日志 `混合检索 topK=5 fetchK=20` | ✅ |
| 2 | Recall@3 不下降（允许 -1pp），且 ≥1 个难例题型 +5pp | R@3 持平；难例四类基线均 100% | 第 3.1/3.2 节 | ⚠️ R@3 达标；难例门槛因饱和无法达成 |
| 3 | 记录 P@3/MRR@5；P@3 下降 >5pp 需与 P1-3 同批 | P@3 持平，MRR +0.005 | 第 3.1 节 | ✅ 无需捆绑 P1-3 |
| 4 | RagTool 输出 ≤ max-top-k，单次输出体积不增 | 仍为 5 条 | `RagToolTest.capsTopK` 通过；52/52 次 hybrid 响应均 5 条 | ✅ |
| 5 | 检索 P95 增幅 ≤30% | 中位 P95 -0.3%，最差 +20.3% | 第四节 | ✅ |

定向单测（19 个）全部通过：`PgVectorRepositoryTest`(3)、`EsRagSearchServiceTest`(3)、`HybridRetrieverTest`(7)、`HybridRagSearchServiceTest`(2)、`KnowledgeControllerBenchmarkTest`(3)、`RagToolTest`(1)。
Python：`validate_questions.py` 通过；`test_*.py` 4 个通过。

## 六、结论与建议

1. **保留 multiplier=4**：在不损失 Precision、不增加延迟的前提下，补齐了 hybrid 的 Recall@5 与少量 MRR。
2. **P0-2 的核心瓶颈是知识库规模**：当前仅 12 块，fetchK=20 已覆盖全库；候选池不再是限制因素。P1-4 扩库到 ≥30 篇后，应重跑本评测，届时 multiplier 4 vs 6 才可能有差异。
3. **难例 Recall@3 已饱和**：P0-1 刻意构造的区分度主要体现在三策略差异与 Precision/MRR，hybrid 难例 R@3 无提升空间。后续优化应优先看 Precision@3（当前 39.1%）、MRR 与线上噪声率，而非继续追 R@3。
4. 下一步建议按原排期进入 **P0-3 Query 构造规则化**；Rerank（P1-3）可独立推进，不再与 P0-2 捆绑。

## 七、复现

```bash
python -I benchmark/validate_questions.py
PYTHONIOENCODING=utf-8 python benchmark/run_benchmark.py
PYTHONIOENCODING=utf-8 python benchmark/p0_2/measure_latency.py <tag>
```

原始产物（未提交）：`benchmark/p0_2/`（基线/两轮 m=4 结果与日志、3 次延迟样本、应用日志）。
