# Phase 5 真实验证记录（2026-12-23）

> 任务：简要分析 2025-2026 年 AI 芯片产业链的主要供给瓶颈与国产化替代进展，制作简要研究报告（五章结构）
> conversationId：`p0-baseline-20261222_232047`
> 模型配置：弱模型 `qwen3.7-flash`（备用 `qwen-flash`），强模型 `qwen4-35b-a3b`（备用 `deepseek-v4.1-flash-1214`）；业务缓存总开关 `xtfcg.cache.enabled=false`（本次仅验证 Prompt/历史瘦身）

## 一、真实任务结果

- 结果：`DONE=True`（收到 `result` + `end 任务流程结束`）；任务正常走到审核/返修闭环
- 流程：3 批并行采集（3+2+2）→ Analyst → Writer → Reviewer → 2 轮返修 → `done(success=false)`（终审 `passed=false`，如实披露未通过原因）
- 耗时：1798.941s（约 30 min）
- LLM 调用：75 次
- 外部调用：`ragSearch=6, tavilyQuery=23, embeddingCall=8, embeddingTexts=8`

| 指标 | 本次 Phase 5 | 首次基线（长任务，超时取消） | Phase 4（长任务，超时取消） |
|---|---:|---:|---:|
| 耗时 | 1798.9s | 2399.975s | 2358.878s |
| LLM 调用 | 75 | 105 | 95 |
| input tokens | 498,167 | 667,697 | 579,201 |
| output tokens | 200,089 | 271,255 | 226,952 |
| 总 tokens | 698,256 | 938,952 | 806,153 |
| main-agent（in/out） | 306,355 / 174,169 | 452,962 / 238,853 | 416,024 / 211,165 |
| plan-agent（in/out） | 191,812 / 25,920 | 214,735 / 32,402 | 163,177 / 15,787 |

> 说明：本次任务范围更窄且完整跑完，与之前两条被中断的长任务不可直接按总量对比；以下 thinking 长度是同类指标的直接对比。

## 二、提示词精简效果

| 运行 | thinking 条数 | 平均长度 | 中位数 | 最大 |
|---|---:|---:|---:|---:|
| 首次基线 | 20 | 193.0 字 | 210.5 | 268 |
| Phase 4 | 20 | 226.7 字 | 229.5 | 343 |
| **Phase 5** | 21 | **80.9 字** | **74** | **148** |

Phase 5 满足“约 150 字以内”约束，平均长度较首次基线下降约 58%。

## 三、历史压缩生效证据

- `[ResearcherNode] 历史压缩：12955 -> 9475 tokens（预算 12000，压缩 1 条观察 / 0 条 assistant 摘要）`
- `[PlannerNode] 历史压缩后仍超预算：22679 > 12000（压缩 7 条观察 / 1 条 assistant 摘要）`
- 旧 assistant 的 `current_state` 压缩路径已触发；Planner 仍存在超预算（subTask/任务链文本较长），`history-token-budget` 默认 12000 保持不变。

## 四、契约 canary（--live）

- 默认 fixture 模型 `qwen4-max`：**0/5 PASS**，API 返回 403 Forbidden
- 改用当前配置强模型 `qwen4-35b-a3b`（`--model qwen4-35b-a3b`）：
  - 首轮 4/5 PASS（`outline-conflict` 读超时）
  - `outline-conflict` 单独重试 PASS
  - 合计 **5/5 PASS**
- 原始输出：`benchmark/cache_baseline/contract_canary_phase5/`（24KB，未入库）
- 备注：fixture 默认 `model` 仍为 `qwen4-max`，运行时可加 `--model qwen4-35b-a3b` 覆盖。

## 五、产物

- 运行日志/采集：`benchmark/cache_baseline/app_phase5.log`、`ws_phase5.log`、`capture_phase5_20261222.jsonl`
- 契约 canary 输出：`benchmark/cache_baseline/contract_canary_phase5/`
