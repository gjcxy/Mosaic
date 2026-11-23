# 召回优化任务进度与可选项评估

> 日期：2026-11-24
> 分支：`refactor/memory-api-packages`（最新提交 `271c12c`，未 push）
> 结论：P0-0 → P0-3、P1-1 → P1-5、P2-1 全部完成；默认配置冻结，剩余可选项当前均不建议立即投入。

## 1. 一句话结论

召回链路已完成从「评估集 → Query → 候选池 → 精排/改写 → 知识库治理 → 覆盖度跟踪 → RRF 调参」的完整闭环。当前默认配置下 hybrid **R@3 94.2% / R@5 98.1% / P@3 35.9% / MRR 0.804 / NDCG 0.829**（52 题，块级 gold，30 篇/36 块）。除 K11 因 `min-score=0.35` 下向量通道为空导致 R@5 未满外，无已知召回回归；RRF k 网格三组均未达到验收幅度，保持 k=60。

## 2. 完成情况

| 阶段 | 内容 | 提交 | 结论 / 默认状态 |
|---|---|---|---|
| P0-0 | 全链路重采基线、修复对照 | `98fc765` | 完成；报告 `P0_0_BASELINE.md` |
| P0-1 | 52 题块级评测集、Recall/Precision/MRR | `88493a9`、`0f61f3b` | 完成；P@3 上限 42.3% |
| P0-2 | 候选池 multiplier 2→4 | `dea4694` | 完成；multiplier 保持 4 |
| P0-3 | Query 规则（≤8 词、媒体名分离、长 query 拆分） | `d31b417`、`a2577da` | 完成；生效 query ≤8 词 |
| P1-1 | Query 改写 + 多查询 RRF | `62fee8b` | A/B 收益有限、+0.5–0.7s；**默认关闭** |
| P1-2 | 结构化分块 + heading | `b1a8ad4` | 相对 legacy 文档级无提升、K11 回归；**默认关闭** |
| P1-3 | Rerank（gte-rerank-v2） | `a1b8843` | P@3/MRR/NDCG 未提升、+196ms；**默认关闭** |
| P1-4 | 扩库、min-score、multiplier、文档标签与生产过滤 | `f9baaa3`、`7254cac`→`1d59990`、`c9f3f8f` | 完成；30 篇/36 块，`domain=ai_industry` |
| P1-5 | 覆盖度跟踪与重复搜索拦截 | `ffd396b` | 单测 27 通过；真实任务 37 次搜索 0 重复 |
| — | Reviewer 返修读取旧文件 ID 修复 | `91496b5` | 完成；7 个 Reviewer 定向测试通过 |
| P2-1 | RRF k 网格 40/60/80 | `f772ebd` | 三组未达幅度；**保持 k=60** |
| — | README / 评测基线同步 | `271c12c` | 完成 |

## 3. 当前基线（k=60，52 题）

| 策略 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| hybrid（生产默认） | 94.2% | 98.1% | 35.9% | 0.804 | 0.829 |
| rewrite（评测强制，生产关闭） | 96.2% | 98.1% | 35.9% | 0.806 | 0.834 |
| vector | 92.3% | 92.3% | 34.6% | 0.747 | 0.757 |
| es | 88.5% | 92.3% | 34.6% | 0.794 | 0.801 |

- P@3 理论上限 **42.3%**（39 题仅 1 个 gold 块、12 题 2 个、1 题 3 个），当前距上限 6.4pp。
- K11（论文引用页码）在 k=60 下向量通道为空、ES 排第 6，hybrid 掉出 top-5；k=40 可拉回 top-5，但 MRR/P@3 未达 P2-1 验收幅度，故未切换。

## 4. 当前默认配置

```yaml
xtfcg.rag.hybrid:
  rrf-k: 60
  per-channel-multiplier: 4
  vector-min-score: 0.35
xtfcg.rag.retrieval.domain: ai_industry
xtfcg.rag.hybrid.rerank.enabled: false
xtfcg.rag.rewrite.enabled: false
xtfcg.rag.chunking.structured-enabled: false
```

说明：`application.yaml` 工作区还有未提交的运行配置（执行/规划模型临时切到 `deepseek-v4.1-flash-1017` / `kimi-k3.1-pro`，`sectioned-enabled=true` 等），不影响上述检索基线；提交前需与用户确认是否保留。

## 5. 可选项必要性评估

| 可选项 | 现状 / 证据 | 预期收益 | 成本 / 风险 | 必要性 | 建议 |
|---|---|---|---|---|---|
| P1-1 prompt few-shot 调优 | 改写默认关闭；A/B R@3 持平、MRR +0.9pp、NDCG +0.7pp、P@3 -1.3pp、+0.5–0.7s | 降低改写 token/延迟，或挽回 P@3 | 只影响启用改写的场景；需多轮 A/B | 低 | **暂不做**；若产品决定启用改写，再先调 prompt |
| P1-3b RRF + 精排加权融合 | 当前 rerank 默认关闭；开启组 P@3 -0.6pp、MRR -0.8pp、NDCG -1.2pp、+196ms | 可能挽回 P@3/NDCG，保留 R@3 收益 | 需调权重、代码改动、延迟预算 | 低-中 | **暂不做**；只有硬例召回成为产品瓶颈且可接受 +200ms 时再评估 |
| P1-2b 小块合并 / 父子双层 | 结构化分块已无提升；当前 30 篇/36 块，多为单块文档 | 长文档/大语料下可能提升语义完整性 | 分块与评测体系改动大，小语料无收益 | 低 | **暂不做**；知识库扩到数百/数千块或引入长文档后再 A/B |
| P2-1 按场景加权（术语→ES、语义→向量） | k 网格完成；hybrid 已同时领先三通道；P@3 接近上限 | 可能改善 K11/C2 这类单通道偏好的题 | 需 query 分类/路由，误判会伤另一类题 | 中-低 | **暂不做**；若出现明确的生产检索失败，先用简单启发式原型再 A/B |
| Reviewer 修复后真实任务复验 | 单元测试已覆盖旧/新 ID 场景；修复后尚未跑完整任务 | 确认完整性检查不再误报、报告可正常通过 | 需启动应用 + 约 20 分钟任务 + 模型额度 | 中（验证价值） | **建议做一次**；不阻塞当前默认配置 |
| K11 / min-score | 0.35 下 K11 向量通道为空；k=40 可缓解 | 提升 R@5 至 100% | 全局降 min-score 可能伤其他题；需重标定 | 低 | **维持现状**；换 embedding 模型时统一重标定 |
| 清理 5 篇 gold 依赖文档 | 题库 gold 依赖这 5 篇，删除需重写题库 | 减少知识库噪声 | 题库重写成本高 | 低 | **题库重写后**再做 |
| `docs/index.html` 分析页 | 未跟踪文件，待定夺 | 无检索收益 | 入库决策 | 低 | 按用户意愿决定，不影响主线 |

## 6. 建议

1. **冻结默认配置**：保持 `rrf-k=60`、`min-score=0.35`、`multiplier=4`、`domain=ai_industry`，rerank/改写/结构化分块关闭。
2. **优先做一次 Reviewer 真实任务复验**：确认 `extractUuid` 修复后完整任务能正常通过审核；这是当前唯一的“已修未复验”项。
3. **不要为了 K11 单独调低 min-score**：收益是一题，代价是全库阈值重标定和潜在回归；等 embedding 模型变化时统一处理。
4. **检索再优化的优先级**：若未来出现明确的生产检索失败，先评估 P2-1 按场景加权（成本较低、可直接利用现有通道差异），再考虑 P1-3b；P1-2b 等语料规模上来后再做。
5. **运行配置与代码分开**：临时模型切换（`deepseek-v4.1-flash-1017` / `kimi-k3.1-pro`）和 `sectioned-enabled=true` 仍在工作区未提交，提交前确认是否作为正式默认。

## 7. 证据与入口

- 总入口：`docs/superpowers/NEXT_SESSION_P1_4.md`
- 评测：`docs/superpowers/P0_1_BENCHMARK.md`、`benchmark/benchmark_result.md`
- 候选池：`docs/superpowers/P0_2_CANDIDATE_POOL.md`
- Query 规则：`docs/superpowers/P0_3_QUERY_RULES.md`
- 改写：`docs/superpowers/P1_1_QUERY_REWRITE.md`
- 分块：`docs/superpowers/P1_2_CHUNKING.md`
- 精排：`docs/superpowers/P1_3_RERANK.md`
- 知识库噪声/标签：`docs/superpowers/P1_4_KB_NOISE.md`
- 覆盖度：`docs/superpowers/P1_5_COVERAGE.md`
- RRF k 网格：`docs/superpowers/P2_1_RRF_K.md`
- 原始结果：`benchmark/p2_1/k{40,60,80}.{json,md}`、`benchmark/p1_4/`、`benchmark/p1_5/`

## 8. 工作区状态

- 最新提交 `271c12c`，未 push。
- 未提交：`src/main/resources/application.yaml`（模型切换、sectioned-enabled 等运行配置）。
- 未跟踪：`benchmark/p0_*`、`p1_*`、`p2_1/` 原始产物、`REPAIR.md`、`docs/index.html` 等既有内容。
