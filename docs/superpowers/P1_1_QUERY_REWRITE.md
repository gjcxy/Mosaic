# P1-1 Query 改写与扩展报告（2026-11-21）

> 目标：解决“用户说法和文档写法对不上”，用轻量模型把问题扩展为同义/子意图 query。
> 实现：`QueryRewriteService`（qwen-flash）+ `HybridRetriever.retrieveWithRewrite` 多查询 RRF 合并；benchmark 新增 `rewrite` 策略强制开启做 A/B。
> 结论：**改写链路可用、延迟/token 达标、回退可靠；A/B 未通过主要门槛——四类难例 Recall@3 基线已全部 100%，无 +5pp 空间。整体 Recall@3 持平 98.1%，MRR/NDCG 小幅提升（+0.009/+0.007），P@3 -1.3pp。默认关闭。**

---

## 一、实现

| 文件 | 变更 |
|---|---|
| `rag/retrieval/QueryRewriteService.java`（新增） | qwen-flash 非流式改写：原 query + 最多 2 条；JSON 数组解析、去重/上限；异常/超时/空输出回退原 query；日志含耗时与 token |
| `rag/config/RagProperties.java` | `rewrite.*`：enabled/base-url/api-key/model/timeout-ms/max-tokens/max-queries/temperature |
| `rag/retrieval/HybridRetriever.java` | `retrieveWithRewrite`：原 query 与改写 query 各自检索，按跨查询 RRF 合并去重后截断 topK；`mergeMultiQuery` 单测 |
| `rag/retrieval/HybridRagSearchService.java` | 检索入口改为 `retrieveWithRewrite`；开关关闭时行为与原来一致 |
| `controller/KnowledgeController.java` | `/knowledge/benchmark` 新增 `strategy=rewrite`（评测强制改写） |
| `benchmark/run_benchmark.py` | 策略扩展为 hybrid/rewrite/vector/es，表头动态生成 |
| `application.yaml` | `xtfcg.rag.rewrite` 配置块；`enabled: false` |

- 改写关闭、API Key 缺失、超时（1.5s）、HTTP 错误、空输出、非 JSON 数组：统一回退原 query，不阻断检索。
- 原 query 固定排在生效列表第一位；改写去重后最多共 3 条。
- 生产开关只影响 `HybridRagSearchService`；benchmark 的 `rewrite` 策略用 `force=true`，不受开关影响，便于 A/B。

## 二、A/B 结果（52 题，块级 gold）

| 策略 | Recall@3 | Precision@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|
| hybrid（不改写） | 98.1% | 39.1% | 0.845 | 0.880 |
| **rewrite（强制改写）** | **98.1%** | 37.8% | **0.854** | **0.887** |
| vector | 94.2% | 37.8% | 0.796 | 0.828 |
| es | 94.2% | 37.2% | 0.888 | 0.908 |

- 整体 Recall@3 持平；MRR +0.009、NDCG +0.007；P@3 -1.3pp。
- 改写对语义类最有效：semantic MRR 0.818 → 0.955；paraphrase 难例 MRR 0.818 → 0.955、NDCG 0.871 → 0.972。
- 逐题：8 题变化，4 题改善（S4/S9/S11 MRR 到 1.0，X3 NDCG 到 1.0），4 题退步（F5/K5 MRR 1.0→0.5，X7/X10 P@3 0.667→0.333）。
- 典型改写：`2026年中国人工智能产业规模预计达到多少亿元？` → 追加 `2026年中国人工智能产业规模预测 亿元`；`智能研究助手的产品核心定位是什么？` → 追加 `智能研究助手 核心定位`。模型偏向关键词化，而非强同义词扩展。

### 2.1 难例分层

| 难例 | Recall@3（hybrid → rewrite） | MRR@5 | NDCG@5 |
|---|---|---|---|
| paraphrase | 100.0% → 100.0% | 0.818 → **0.955** | 0.871 → **0.972** |
| multi_hop | 100.0% → 100.0% | 0.819 → 0.819 | 0.840 → 0.840 |
| time | 100.0% → 100.0% | 1.000 → 1.000 | 0.985 → 0.982 |
| negation | 100.0% → 100.0% | 0.567 → 0.567 | 0.693 → 0.693 |

- 四类难例 hybrid Recall@3 基线全部 100%，**+5pp 目标无提升空间**（与 P0-2 难例、P1-3 P@3 同类）。

## 三、延迟与 token

应用日志 52 次改写，0 失败：

| 指标 | P50 | P95 | Max |
|---|---:|---:|---:|
| 改写耗时 | 469ms | **734ms** | 745ms |
| total tokens | 132 | **165** | 183 |

- P95 734ms ≤1s、token P95 165 ≤200，均达标。
- 改写发生在每次知识库检索前（含 Researcher 启动预检索与 RagTool 调用），开启后单次 KB 检索增加约 0.5-0.7s。

## 四、验收核对

| # | 标准 | 结果 | 判定 |
|---|---|---|---|
| 1 | 改写层检索前执行；异常/超时/空输出回退原 query；单测覆盖三种回退 | 实现 + `QueryRewriteServiceTest` 7 个用例；52 次在线改写 0 失败 | ✅ |
| 2 | 四类难例 Recall@3 相对不改写 +5pp，整体 Recall@3 不下降 | 整体 98.1% 持平 ✅；四类难例基线均 100%，**+5pp 不可达** ❌；MRR/NDCG 小幅提升 | ⚠️ 部分达成（主门槛无空间） |
| 3 | 单次改写 P95 ≤1s，新增 token ≤200/query | P95 734ms、token P95 165 | ✅ |
| 4 | 原 query 与改写 query 均落日志，可审计 | `查询改写完成：{}ms，tokens={}，原始[...] → [...]` | ✅ |

测试：`QueryRewriteServiceTest` 7、`HybridRetrieverTest` 15、`HybridRagSearchServiceTest` 2、`KnowledgeControllerBenchmarkTest` 4，检索链路 37 个定向测试 + Python 6 个全部通过。

## 五、结论与后续

1. **默认关闭**（`xtfcg.rag.rewrite.enabled=false`）：主验收目标（难例 R@3 +5pp）因基线饱和不可达；收益仅为 MRR/NDCG 小幅提升，且每次 KB 检索增加约 0.5-0.7s 与改写 token。代码/开关/回退保留，可按场景开启。
2. 改写 prompt 目前偏向“关键词化”，同义词扩展有限。若继续优化，建议加 few-shot 示例或改为“同义词 + 上位词 + 子问题”结构化输出，再跑 A/B。
3. 与 P1-3 一样，验收阈值需按当前基线重设：难例 R@3 已全 100%，后续以 NDCG/MRR/Precision 为主。
4. 下一步按排期进入 **P1-2 分块策略优化**（递归 + 结构感知），或先做一次 P1-1 prompt 调优小实验。

## 六、复现

```bash
# 4 策略 A/B（rewrite 策略会真实调用 qwen-flash）
python benchmark/run_benchmark.py
```

产物：`benchmark/p1_1/rewrite_ab_result.*`、`benchmark/p1_1/app_rewrite_ab.log`（含逐次改写耗时/token）。
