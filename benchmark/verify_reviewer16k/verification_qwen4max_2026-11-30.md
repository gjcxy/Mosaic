# Reviewer-Judge 流式化验收（qwen4-max，2026-11-30）

## 结论

- ✅ `f1e7c14 fix(reviewer): 结构化判定改流式聚合` 在真实应用中完整验收通过：Reviewer-Eval 与 Reviewer-Judge **全部走 qwen4-max primary**，Judge 两次均流式一次完成（42.0s / 32.2s），`max_tokens=16384`、`finish=STOP`、JSON 合法。
- ✅ 本轮 15 次 plan-agent 调用全部 `candidate=primary attempt=1 outcome=success`：**无重试、无降级、无 180s 空等**。
- ✅ qwen4-max 20.6k Judge 输入直连流式 canary：82.6s、`finish=stop`、JSON 合法（kimi 同输入 343.9s）。
- 任务最终仍因报告**内容/章节契约**未通过审核（终审确定性检查缺 `研究背景`；两轮 Judge 分别 68 / 51 分，指出数据口径错误与章节缺失），与流式改造无关。

## 运行信息

| 项 | 值 |
|---|---|
| 代码 | `refactor/memory-api-packages` @ `f1e7c14` |
| 配置 | `plan-model.model-name: qwen4-max`（本地未提交的 `application.yaml`）；备用仍为 deepseek-v4.1-flash |
| conversationId | `p0-baseline-20261130_182656` |
| 时间 | 2026-11-30 18:26:57 → 18:36:26（约 9.5 分钟） |
| 采集 | `benchmark/verify_reviewer16k/capture_qwen4max.jsonl`（545 行） |
| 应用日志 | `benchmark/verify_reviewer16k/app_qwen4max.log` |

## Reviewer 调用链（Langfuse）

| 时间 | Agent | 模型 | finish | max_tokens | input | output | 耗时 | 判定 |
|---|---|---|---:|---:|---:|---:|---:|---|
| 18:32:08 → 18:32:22 | Reviewer-Eval #1 | qwen4-max | STOP | 16384 | 4,635 | 1,283 | 14.4s | relevancy 0.82 / correctness 0.72 / faithfulness 0.70 |
| 18:32:22 → 18:33:04 | **Reviewer-Judge #1** | qwen4-max | **STOP** | **16384** | 5,790 | 3,931 | **42.0s** | passed=false, score 68，JSON 完整 |
| 18:34:12 → 18:34:24 | Reviewer-Eval #2 | qwen4-max | STOP | 16384 | 4,709 | 1,025 | 12.5s | relevancy 0.45 / correctness 0.58 / faithfulness 0.50 |
| 18:34:24 → 18:34:56 | **Reviewer-Judge #2** | qwen4-max | **STOP** | **16384** | 5,841 | 3,438 | **32.2s** | passed=false, score 51，JSON 完整 |

两次 Judge 输出均为合法 JSON（`current_state` + `action`），完整包含 `quality_check` 与修订建议。

## 网关调用

`app_qwen4max.log` 中 plan-agent 共 15 次调用，全部：

```text
role=plan-agent candidate=primary attempt=1 stream=... outcome=success
```

无 `DefaultLlmGateway` 重试/降级/熔断记录；无 `kind=TIMEOUT`。

## qwen4-max canary（20.6k 输入）

- 输入：2026-11-25 trace 的 Reviewer-Judge 原始输入（20,600 prompt tokens）
- 调用：DashScope OpenAI 兼容端点，`max_tokens=16384`，`stream=true`
- 结果：82.6s，`finish=stop`，completion 8,439 tokens（推理 4,313 + 正文 4,126），首事件 2.6s、首正文 46.2s，JSON 合法
- 对照：kimi 同输入流式 343.9s；kimi 非流式则在 180s 被硬切

## 任务终态（与 Judge 无关）

- 报告已生成：`f9628b5e9fb24bd3994a287497db41f4`。
- 终审确定性完整性检查未通过：`缺少章节：研究背景`，按 `passed=false` 收尾。
- 两轮 Judge 已指出报告的数据口径与章节问题（如「2026年招聘规模同比下降8%」误写为「毕业生规模下降8%」、15.3万裁员数据来源不一致等），属于内容质量问题，可独立排查。

## 产物

| 文件 | 说明 |
|---|---|
| `benchmark/verify_reviewer16k/app_qwen4max.log` | 本轮应用日志 |
| `benchmark/verify_reviewer16k/capture_qwen4max.jsonl` | STOMP 全量消息（545 行） |
| `benchmark/verify_reviewer16k/window_qwen4max.json` | 18:25–18:37 窗口 observations |
| `benchmark/verify_reviewer16k/canary_qwen4max_stream_20k.json` | qwen4-max 流式 canary |

## 后续

1. Reviewer-Judge 流式化已完成验收，无需再等 kimi 额度；若切回 kimi，先按 [[dashscope-kimi-quota-2026-11]] 探测额度。
2. 报告缺「研究背景」章节与数据口径错误是后续可排查的内容问题。
3. `application.yaml` 的 qwen4-max 本地修改仍未提交（按用户习惯保留在工作区）。

## 2026-11-30 补记：终审缺章根因与修复（`299f249`）

- **根因**：Reviewer-Judge #2 的 revision_suggestions 明确要求把「研究背景/核心结论/关键发现/不足与风险/建议」结构重构为 6 章（执行摘要→冲击现状→结构性分化→成因→趋势研判与应对建议→数据局限）；Planner 原样写入最终 writerAgent 子任务；Writer 大纲服从该显式骨架，缺「研究背景」与「核心结论」。大纲层没有契约校验，整篇生成后才被确定性检查判缺章，且已是最后一轮返修，直接失败。
- **修复**：
  - `WriterNode` 大纲解析后按 `xtfcg.ai.report.required-sections` 补齐缺失章节（别名/「关键发现」前缀沿用完整性检查口径），逐章生成前保证契约满足；
  - Planner / Reviewer / 大纲系统提示词增加「不得删除或重命名必需章节」约束；
  - 新增 `WriterNodeOutlineContractTest` 3 个用例，定向回归 17 个用例全绿。
- **验证**：单测覆盖本次失败的 6 章大纲（缺研究背景/核心结论）→ 自动补为 8 章；真实任务复跑通过（`p0-baseline-20261130_221517`，passed=true 81 分，报告 5 章齐全），见 `verification_outline_fix_2026-11-30.md`。
