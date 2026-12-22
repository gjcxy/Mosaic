# P1-3 Rerank 精排 120 题复测（2026-12-23）

> 背景：原 52 题评测中纯精排净效果为负（P@3/NDCG 略降），因此 `xtfcg.rag.hybrid.rerank.enabled` 默认关闭；将题库扩展到 120 题后复测，结论反转，现改为**默认开启**。
> 实现：DashScope `gte-rerank-v2` 远程精排；`HybridRetriever` 融合后取 top-20 候选重排并截断 topK；任何异常/超时回退 RRF 顺序。

## 1. 评测设置

- 题库：120 题（5 类题型 + 4 类难例，块级 gold），知识库运行库 30 篇 / 36 块
- A/B：仅切换 `xtfcg.rag.hybrid.rerank.enabled`（false / true），各自重启应用；其余配置不变
- 指标：`benchmark/run_benchmark.py` 四策略（hybrid / rewrite / vector / es）
- 延迟：`benchmark/p0_2/measure_latency.py <tag>`（120 题逐题 hybrid 计时）

## 2. 总体结果（块级 gold）

| 策略 | Recall@3 | Recall@5 | Precision@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| **hybrid + rerank** | **99.2%** | **100.0%** | **38.6%** | **0.916** | **0.932** |
| hybrid（rerank 关闭基线） | 96.7% | 99.2% | 36.9% | 0.901 | 0.912 |
| rewrite + rerank | 100.0% | 100.0% | 38.3% | 0.910 | 0.929 |
| rewrite（rerank 关闭） | 97.5% | 98.3% | 37.5% | 0.891 | 0.908 |
| vector（不受 rerank 影响） | 96.7% (off) / 95.8% (on) | 96.7% | 37.5% | 0.886 / 0.885 | 0.891 |
| es（不受 rerank 影响） | 94.2% | 95.8% / 96.7% | 36.1% / 35.8% | 0.893 / 0.885 | 0.885 / 0.880 |

**hybrid 变化（关闭 → 开启）**：

| 指标 | 关闭 | 开启 | 变化 |
|---|---:|---:|---:|
| Recall@3 | 96.7% | 99.2% | **+2.5pp** |
| Recall@5 | 99.2% | 100.0% | +0.8pp |
| Precision@3 | 36.9% | 38.6% | **+1.7pp** |
| MRR@5 | 0.901 | 0.916 | +0.015 |
| NDCG@5 | 0.912 | 0.932 | +0.020 |

> vector / ES 不经过 rerank，其 0~1pp 差异来自 embedding 接口近似并列排序抖动，属噪声；`not-all-hit` 10（关闭）→ 11（开启）差异同样来自该抖动。

## 3. 延迟（120 题 hybrid 逐题，ms）

| 配置 | min | P50 | P95 | 均值 | 最大 |
|---|---:|---:|---:|---:|---:|
| rerank 关闭 | 134.2 | 184.0 | 231.7 | 187.9 | 287.1 |
| rerank 开启 | 307.6 | **374.1** | **453.0** | 380.6 | 481.6 |

- P50 增加约 **190ms**，P95 增加约 **221ms**（远程 rerank API 约 280~310ms/20 候选）
- 对分钟级研究报告采集任务，该延迟可接受；研究质量收益（R@3 +2.5pp、NDCG +0.02）优先
- 精排异常/超时仍由 `HybridRetriever.reorder` 自动回退 RRF 顺序（`RerankServiceTest` / `HybridRetrieverTest` 覆盖）

## 4. 结论与配置

- **120 题复测：rerank 有效**（52 题的负结论是样本量/题集分布导致的误判）
- 配置：`xtfcg.rag.hybrid.rerank.enabled=true`（当前默认开启）；`top-n=20`、`model=gte-rerank-v2`、`timeout-ms=3000`、`max-doc-chars=1200`
- 缓存注意：`HybridRagSearchService` 的 RAG 缓存 key 含 `rerank.enabled` 配置指纹，切换开关自动换 key；`/knowledge/benchmark` 始终实时检索（`CacheBypass` 旁路）
- 关闭/回退：`xtfcg.rag.hybrid.rerank.enabled=false` 即可回到纯 RRF

## 5. 产物

- A/B 结果：`benchmark/p1_3/rerank_off_120_result.md/json`、`benchmark/p1_3/rerank_on_120_result.md/json`
- 延迟：`benchmark/p0_2/latency_120_rerank_off.json`、`benchmark/p0_2/latency_120_rerank_on.json`
- 运行日志：`benchmark/cache_baseline/app_rerank_off_120.log`、`app_rerank_on_120.log`、`benchmark120.log`、`benchmark120_rerank_on.log`
- 复跑：

```bash
python benchmark/run_benchmark.py
python benchmark/p0_2/measure_latency.py 120_rerank_on
```
