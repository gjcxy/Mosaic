# 下次会话入口（P1-2 已完成，下一项 P1-4）

> 最后更新：2026-11-22
> 分支：`refactor/memory-api-packages`（未 push）
> 当前状态：P0-0 → P0-3、P1-1、P1-3、P1-2 已落地；**默认配置下 rerank/改写/结构化分块均关闭**，等价于 P0-2 基线（legacy 12 块）。
> P1-2 结论：结构化分块达到预设绝对阈值，但文档级相对 legacy 无提升（K11 一题回归），默认保持关闭；详见 `docs/superpowers/P1_2_CHUNKING.md`。
> 一句话入口：新会话先说「继续召回优化 P1-4」，先读 `docs/superpowers/NEXT_SESSION_P1_4.md` 与进度记忆。
> 下一项详细入口：**`docs/superpowers/NEXT_SESSION_P1_4.md`**。

---

## 1. 已完成与提交

| 提交 | 内容 |
|---|---|
| `b1a8ad4` | P1-2 结构化分块 + heading 元数据 + A/B 脚本（默认关闭） |
| `62fee8b` | P1-1 查询改写与多查询融合（qwen-flash，默认关闭） |
| `a1b8843` | P1-3 融合后精排（gte-rerank-v2，默认关闭） |
| `a2577da` | P0-3 拆分结果轮转合并 + 噪声率初判 |
| `d31b417` | P0-3 Query 规则化（≤8 词、超长拆分、媒体名剥离） |
| `dea4694` | P0-2 召回候选池 multiplier 2→4 |
| `0f61f3b` / `88493a9` / `98fc765` | P0-1 52 题块级评测 / chunkKey / P0-0 基线 |

**默认配置**：

- `xtfcg.rag.hybrid.per-channel-multiplier: 4`
- `xtfcg.rag.hybrid.rerank.enabled: false`
- `xtfcg.rag.rewrite.enabled: false`
- `xtfcg.rag.chunking.structured-enabled: false`（`heading-in-embedding: true`）

**默认基线（52 题，块级 gold）**：

| 策略 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| hybrid | 98.1% | 100.0% | 39.1% | 0.845 | 0.880 |
| vector | 94.2% | 96.2% | 37.8% | 0.796-0.806 | 0.828-0.835 |
| es | 94.2% | 100.0% | 37.2% | 0.888 | 0.908 |

## 2. 环境与模型

### 基础设施

- pgvector 容器 `orchestra` :5433（12 块）；ES 8.13.4 :9201（`knowledge` 索引 12 条）；Redis :6379 db=2。
- 应用 :8090，`-Xmx1024m`；本次会话结束时应用仍在运行（rerank/改写关闭）。
- `/actuator/health` 的 `elasticsearch` 为 DOWN 属已知客户端/服务端字段不兼容，不影响检索。

### 模型

| 用途 | 当前模型 | 备注 |
|---|---|---|
| agent | `qwen3.8-flash` | 直连调用曾报免费额度耗尽；应用内可能走 fallback `qwen3.8-max-0902` |
| plan | `kimi-k3` | 403 免费额度耗尽时降级 `deepseek-v4.1-flash`（预期） |
| embedding | `qwen3.7-text-embedding-flash` | DashScope，1024 维 |
| rerank | `gte-rerank-v2` | 20 候选约 276-308ms；默认关闭 |
| rewrite | `qwen-flash` | 实测约 520ms/110 tokens；`qwen-turbo` 当前 429 限流；默认关闭 |

## 3. 剩余任务（按优先级）

| 优先级 | 任务 | 要点 |
|---|---|---|
| **P1-4** | 知识库噪声治理 | `vector-min-score` 定值（候选 0.75）、文档类型标签、扩库 ≥30 篇、清理 `tavily_rag_guide` 等无关文档；扩库后重跑 P0-2 multiplier 4 vs 6，并用 `benchmark/p1_2/` 脚本复测 structured 分块 |
| **P1-5** | 覆盖度跟踪代码化 | `ResearcherNode` 维护 `coveredDimensions`，派发前拒绝重复 query；单测 Jest 类 Jaccard ≥0.8 |
| **P2-1** | RRF 参数调优 | k ∈ {40,60,80} 网格搜索；注意 P@3 上限 42.3%，以 MRR/NDCG 为主指标 |
| 可选 | P1-1 prompt 调优 | 加 few-shot 同义词/子问题示例，重跑 `rewrite` 策略 A/B |
| 可选 | P1-3b | RRF 分与精排分加权融合（如 0.5/0.5），解决纯精排过度干预 |

**验收阈值提醒**：P0-2 难例 +5pp、P0-3 空响应 -50%/噪声 -20pp、P1-1 难例 +5pp、P1-3 P@3 +10pp 均因基线饱和**数学不可达**（难例 R@3 已全 100%、空响应基线 0、噪声基线 15%、P@3 上限 42.3%）。后续新任务请先算理论上限，优先用 NDCG/MRR 或扩库后的新基线。

## 4. 已知 backlog

1. 报告缺精确标题「关键发现」「不足与风险」；需让 Planner/Writer 大纲对齐 `xtfcg.ai.report.required-sections`。
2. 非流式 fallback 仍无统一超时（P0-0 观测到一次 180s）。
3. ES health DOWN：客户端 8.18.8 vs 服务端 8.13.4 缺 `unassignedPrimaryShards`；检索正常。
4. `kimi-k3` 403、main-agent 流式失败/降级率偏高；直连 `qwen3.8-flash` 免费额度曾耗尽。
5. README 评测表仍是 P0-1 三策略、无 NDCG；需在指标稳定后同步。
6. `docs/superpowers/STATUS.md` 有未提交改动（用户选择暂不提交）。
7. `application.yaml` 还有用户运行配置未提交（`sectioned-enabled=true`、候选 `timeoutMs=180000`、模型切换等）；已提交的只有 multiplier/rerank/rewrite 三块。

## 5. 未跟踪产物（不要误删）

`benchmark/p0_0/`、`benchmark/p0_2/`（部分）、`benchmark/p0_3/`（部分）、`benchmark/p1_1/`、`benchmark/p1_3/`、`benchmark/p1_2/`（P1-2 快照/结果/脚本）、`ws_research_capture.py`、`docs/index.html`、`REPAIR.md`、`docs/superpowers/2026-11-16-repair-plan.md`、`docs/superpowers/RECALL_ISSUE.md`、`docs/superpowers/NEXT_SESSION_P0_2.md`、`docs/superpowers/P1_2_CHUNKING.md`、`docs/superpowers/specs/2026-11-21-p1-2-chunking-design.md`、`docs/superpowers/plans/2026-11-21-p1-2-chunking.md`、本文件。

## 6. 下次快速启动

```bash
# 1) 基础设施（按实际状态）
docker ps --format '{{.Names}}\t{{.Ports}}'          # 期望 orchestra :5433
curl -s http://127.0.0.1:9201/knowledge/_count        # 期望 count=12
"/d/Redis-x64-5.0.14.1/redis-cli.exe" -a 123456 ping  # PONG

# 2) 应用（环境变量 ZHIPU_API_KEY / DASH_SCOPE_API_KEY / TAVILY_API_KEY 已配置）
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m

# 3) 基线校验（应得 hybrid R@3 98.1% / P@3 39.1% / MRR 0.845 / NDCG 0.880）
python -I benchmark/validate_questions.py
python -m unittest discover -s benchmark -p "test_*.py"
python benchmark/run_benchmark.py
```

- 只测受影响模块；提交前必须经用户确认，用户自己 push。
- P1-2 会改动分块与索引，开始前先备份/记录当前 12 块快照，避免 goldChunks 失效。
