# P1-3 Rerank 精排报告（2026-11-20）

> 后续复测（2026-12-23）：120 题评测集上 rerank 明显提升（hybrid R@3 96.7%→99.2%，NDCG 0.912→0.932），已改为默认开启；本报告 52 题结论仅作历史记录，详见 `docs/superpowers/P1_3_RERANK_120.md`。

> 目标：融合后取 top 20 用 cross-encoder/LLM 精排再截断 top 3-5，提升 Precision/NDCG。
> 实现：DashScope `gte-rerank-v2` 远程精排，`HybridRetriever` 融合后调用，异常/超时回退 RRF；配置开关可一键关闭。
> 结论：**功能落地、延迟达标、回退可靠；A/B 未通过——P@3 38.5%（-0.6pp）、NDCG 0.868（-0.012）、MRR 0.837（-0.008），仅 Recall@3 提升至 100%。按约定默认关闭。P@3 +10pp 目标本身不可达：题库块级 gold 决定的 P@3 理论上限仅 42.3%。**

---

## 一、实现

| 文件 | 变更 |
|---|---|
| `rag/retrieval/RerankService.java`（新增） | Hutool 直连 DashScope rerank；`isEnabled()` 需开关 + API Key 同时就绪；解析 `output.results` 并按分降序/下标升序返回 |
| `rag/retrieval/RerankException.java`（新增） | 精排请求/响应异常，调用方回退 RRF |
| `rag/retrieval/HybridRetriever.java` | 融合排序后取 `top-n`（默认 20）候选送精排，按精排顺序截断 topK；异常/超时/缺项回退或补齐 |
| `rag/config/RagProperties.java` | `hybrid.rerank.*`：enabled/top-n/model/base-url/api-key/timeout-ms/max-doc-chars |
| `application.yaml` | `xtfcg.rag.hybrid.rerank` 配置块；`enabled: false`（A/B 未通过） |
| `benchmark/metrics.py` + `run_benchmark.py` | 新增 NDCG@5（二值相关性，IDCG 按 min(gold,k)） |

行为：

- 开关关闭或候选数 ≤ topK 时不调用外部服务，行为与改动前完全一致。
- 精排输入为 `标题 + 换行 + 内容`，单条截断 `max-doc-chars`（默认 1200）。
- 精排返回的下标会做范围与重复校验；响应缺项时按 RRF 原顺序补齐，输出条数不减少。
- 任何异常（HTTP 错误、超时、JSON 非法、下标越界）→ WARN + 回退 RRF 顺序，不阻断检索。

## 二、A/B 设置

- 题库：P0-1 的 52 题、块级 gold；知识库快照 12 块；topK=5。
- 检索配置：`per-channel-multiplier=4`（fetchK=20）、`rrf-k=60`、fallback 关闭。
- 精排：`gte-rerank-v2`、`top-n=20`、`max-doc-chars=1200`、`timeout-ms=3000`。
- 关闭/开启各重启应用；开启组连续跑两次。应用日志无 `rerank 失败`、无 HTTP 错误，A/B 反映真实精排结果。

## 三、结果

| 指标 | rerank 关闭 | rerank 开启 run1 | rerank 开启 run2 | 变化 |
|---|---:|---:|---:|---:|
| Recall@3 | 98.1% | **100.0%** | **100.0%** | **+1.9pp** |
| Recall@5 | 100.0% | 100.0% | 100.0% | 0 |
| Precision@3 | 39.1% | 38.5% | 38.5% | **-0.6pp** |
| MRR@5 | 0.845 | 0.837 | 0.837 | **-0.008** |
| NDCG@5 | 0.880 | 0.868 | 0.868 | **-0.012** |

- 开启组两次运行 hybrid 逐题指标完全一致；仅纯 vector 通道 K10 存在同分/嵌入非确定性，不影响 hybrid。
- 关闭组 hybrid 指标与 P0-2 基线逐项一致（98.1% / 39.1% / 0.845），说明开关关闭时无行为变化。

### 3.1 逐题变化（17 题有变化）

| 改善（6 题） | 变化 |
|---|---|
| C2 | MRR 0.500 → 1.000 |
| F10 | P@3 0.333 → 0.667 |
| K3 | R@3 0 → 1（gold 由 rank 4 升至 rank 1），MRR 0.250 → 1.000 |
| K7 | MRR 0.500 → 1.000 |
| K9 | MRR 0.500 → 1.000 |
| X1 | P@3 0.333 → 0.667，NDCG 0.877 → 0.920 |

| 退步（11 题） | 变化 |
|---|---|
| F2 / F6 / C6 / S1 / X6 | MRR 1.000 → 0.500 或 0.333 |
| C9 | NDCG 0.651 → 0.624 |
| S9 | MRR 0.500 → 0.333 |
| S10 | P@3 0.667 → 0.333，NDCG 0.693 → 0.387 |
| X7 / X9 / X10 | P@3 0.667 → 0.333 |

- 精排把 K3 从“top-5 边缘”提到 rank 1，是 R@3 提升的唯一来源；但它在 11 道原本 RRF 排序更好的题上把 gold 后移，净效果为 Precision/MRR/NDCG 下降。

### 3.2 P@3 目标不可达

题库块级 gold 分布：39 题 1 个 gold、12 题 2 个、1 题 3 个。P@3 的理论上限为

```
(39 × 1/3 + 12 × 2/3 + 1 × 1) / 52 = 22/52 = 42.3%
```

基线 39.1% 距上限仅 **3.2pp**，验收要求的 **+10pp（49.1%）在数学上不可达**；同样，空响应/难例指标也已在 P0-2/P0-3 遇到“基线饱和”。后续验收应改用 NDCG、MRR 或 Recall@K。

## 四、延迟

hybrid 端点逐题计时（52 题，ms）：

| 配置 | P50 | P95 | 均值 | 最大 |
|---|---:|---:|---:|---:|
| rerank 关闭 | 174.5 | 207.3 | 171.7 | 225.0 |
| rerank 开启 | 319.9 | **403.6** | 324.6 | 525.8 |

- P95 增幅 **+196.3ms（+94.7%）**，在 cross-encoder ≤300ms 预算内；远程 rerank API 本身约 276-308ms/20 候选。
- 该方案属“远程 cross-encoder”，不依赖本地模型；若未来切换本地模型，延迟预算需重测。

## 五、验收核对

| # | 标准 | 结果 | 判定 |
|---|---|---|---|
| 1 | 融合后 top 20 精排再截断；异常/超时回退 RRF | 实现 + `HybridRetrieverTest` 覆盖重排/回退/top-n 上限；`RerankServiceTest` 覆盖解析/非法响应/开关 | ✅ |
| 2 | P@3 +10pp、R@3 降幅 ≤1pp、NDCG 提升 | R@3 +1.9pp ✅；P@3 -0.6pp ❌（目标数学不可达，上限 42.3%）；NDCG -0.012 ❌ | ❌ 未通过 |
| 3 | 延迟：cross-encoder P95 ≤300ms | +196.3ms | ✅ |
| 4 | 开关关闭行为与现状完全一致 | 关闭组 hybrid 指标与 P0-2 基线一致；开关单测通过 | ✅ |

测试：`RerankServiceTest` 5 个、`HybridRetrieverTest` 10 个（新增 3 个）、检索链路 29 个定向测试、Python 指标 6 个全部通过。

## 六、结论与后续

1. **按约定默认关闭**（`xtfcg.rag.hybrid.rerank.enabled=false`）：纯精排在本题库上净损失 Precision/MRR/NDCG，不应上线。代码、配置、回退与测试保留，可随时开启。
2. 精排对“召回边缘题”有效（K3 从 rank 4 到 rank 1），但对 RRF 已经排好的题会过度干预。若继续优化，建议尝试 **RRF 分与精排分的加权融合**（如 0.5/0.5），而不是纯精排；可作为 P1-3b 小实验。
3. P@3 验收阈值需重设：块级 gold 上限 42.3%，后续以 NDCG@5/MRR@5 为主指标。
4. 下一步按原排期进入 **P1-1 Query 改写与扩展**；P1-2 分块优化可并行评估。

## 七、产物与复现

- A/B 结果：`benchmark/p1_3/rerank_off_result.*`、`rerank_on_run1_result.*`、`rerank_on_run2_result.*`
- 日志与延迟：`benchmark/p1_3/app_rerank_off.log`、`app_rerank_on.log`、`latency_rerank_off.json`、`latency_rerank_on.json`
- 切换开关后重启应用，跑：
  ```bash
  python benchmark/run_benchmark.py
  python benchmark/p0_2/measure_latency.py <tag>
  ```
