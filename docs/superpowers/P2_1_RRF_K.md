# P2-1 RRF k 网格搜索

> 日期：2026-11-23
> 分支：`refactor/memory-api-packages`
> 状态：已完成；三组均未达到验收幅度，**保持 k=60**

## 1. 实验设置

- 评估集：`benchmark/benchmark_questions.json` 52 题，块级 gold，legacy 36 块。
- 检索配置：`vector-min-score=0.35`、`per-channel-multiplier=4`、`retrieval.domain=ai_industry`（benchmark 端点不过滤）。
- 方法：每次重启应用用命令行覆盖 `--xtfcg.rag.hybrid.rrf-k={40,60,80}`，跑完整 `benchmark/run_benchmark.py`；不改 `application.yaml`。
- 理论上限：P@3 **42.3%**（39 题 1 个 gold、12 题 2 个、1 题 3 个），R@3 上限 100%。

## 2. 结果（52 题，4 策略）

| k | 策略 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|---:|
| 40 | hybrid | 96.2% | 100.0% | 36.5% | 0.808 | 0.837 |
| 40 | rewrite | 94.2% | 100.0% | 36.5% | 0.792 | 0.831 |
| 40 | vector | 92.3% | 92.3% | 34.6% | 0.747 | 0.757 |
| 40 | es | 88.5% | 94.2% | 34.0% | 0.799 | 0.811 |
| 60 | hybrid | 94.2% | 98.1% | 35.9% | 0.804 | 0.829 |
| 60 | rewrite | 96.2% | 98.1% | 35.9% | 0.806 | 0.834 |
| 60 | vector | 92.3% | 92.3% | 34.6% | 0.747 | 0.757 |
| 60 | es | 88.5% | 92.3% | 34.6% | 0.794 | 0.801 |
| 80 | hybrid | 94.2% | 100.0% | 36.5% | 0.789 | 0.825 |
| 80 | rewrite | 96.2% | 98.1% | 36.5% | 0.793 | 0.829 |
| 80 | vector | 92.3% | 92.3% | 35.9% | 0.747 | 0.758 |
| 80 | es | 88.5% | 94.2% | 34.0% | 0.775 | 0.790 |

**hybrid 相对 k=60**
- k=40：R@3 +2.0pp、R@5 +1.9pp、P@3 +0.6pp、MRR +0.004、NDCG +0.008。
- k=80：R@3 持平、R@5 +1.9pp、P@3 +0.6pp、MRR -0.015、NDCG -0.004。

## 3. 逐题差异（hybrid）

| 题号 | k=40 | k=60 | k=80 | 说明 |
|---|---|---|---|---|
| C2 | √ P=0.33 MRR=0.33 | k5 P=0.00 MRR=0.25 | k5 P=0.00 MRR=0.25 | k=40 回到 top-3 |
| K11 | k5 P=0.00 MRR=0.25 | × P=0.00 MRR=0.00 | k5 P=0.00 MRR=0.20 | k=40/80 回到 top-5 |
| X4 | √ P=0.33 MRR=0.33 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.33 | k=40/80 名次后移 |
| C7 | √ MRR=1.00 | √ MRR=1.00 | √ MRR=0.50 | k=80 第 1→2 位 |
| K5 | √ MRR=1.00 | √ MRR=1.00 | √ MRR=0.50 | k=80 第 1→2 位 |
| S10 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.67 MRR=1.00 | k=80 P@3 提升 |

k=40 的收益集中在 C2（R@3）与 K11（R@5），代价是 X4 的 MRR；k=80 的 MRR 下降来自 C7、K5 从第 1 位掉到第 2 位。

## 4. 验收判定

| # | 标准 | 结果 |
|---|---|---|
| 1 | 完成 k ∈ {40,60,80} × 3 策略网格 | ✅ 见第 2 节 |
| 2 | 相对 k=60：R@3 不下降，且 MRR@5 +2pp 或 P@3 +1pp | ❌ k=40：MRR +0.4pp、P@3 +0.6pp；k=80：MRR -1.5pp |
| 3 | 仅改配置、不改代码路径、可一键回退 | ✅ 本次未改 `application.yaml`，k=60 保持 |
| 4 | 未完成 P0-1 不执行 | ✅ P0-1 已完成 |

## 5. 结论

- **保持 `rrf-k: 60`**：三组均未达到验收 #2 的幅度；k=80 还导致 MRR 下降。
- k=40 在 R@3/R@5 上有明显收益（+2.0pp / +1.9pp），但 MRR/P@3 未达门槛；作为备选记录，不纳入默认配置。
- 当前 k=60 的 R@5 98.1% 主要由 K11（向量通道空、ES 第 6 名）造成；k=40 可通过 RRF 权重把 K11 拉回 top-5。若未来 embedding 模型变化、K11 稳定性改变，可重新评估 k=40。

## 6. 产物与复跑

- 结果：`benchmark/p2_1/k40.{json,md}`、`k60.{json,md}`、`k80.{json,md}`
- 日志：`benchmark/p2_1/app_k40.log`、`app_k60.log`、`app_k80.log`
- `benchmark/benchmark_result.{json,md}` 已恢复为 k=60 默认配置结果。

```bash
# 复跑某一档
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m \
  -Dspring-boot.run.arguments=--xtfcg.rag.hybrid.rrf-k=40
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/run_benchmark.py
```

## 7. 后续可选

- 扩展 k=30/20：k=40 的 P@3 距 +1pp 仅差 0.4pp，更低 k 可能越线；MRR +2pp 仍不现实。
- P2-1 的另一个方向「按场景加权」（术语型 query 偏 ES、语义型偏向量）尚未实施，属于代码改动，需另立任务。
