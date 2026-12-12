# Reviewer-Judge 流式化真实验收（2026-11-29 第二轮）

## 结论

- 代码 `f1e7c14 fix(reviewer): 结构化判定改流式聚合` 已在真实应用中生效：Reviewer-Judge 走 `planAgent.stream()`，**不再出现 3×180s 空等**。
- 本轮 Reviewer-Judge 的 kimi 流式调用在 **261ms 内失败**（DashScope 返回 `403 insufficient_quota`，免费额度耗尽），网关按不可重试错误立即降级 deepseek；deepseek 用 **35.8s** 完成判定，`max_tokens=16384`、`finish=STOP`、JSON 合法。
- 因 kimi 免费额度在审核阶段恰好耗尽，**本轮未能现场看到 kimi 完成 Judge**；但同轮更早的 Planner kimi 流式调用多次成功（46~83s），且额度耗尽前的直连 canary 已证明同一 Judge 输入在 kimi 流式下可完成（见下）。
- 本轮唯一的 180s 空闲超时来自 **Planner**（23:08:51，重试第 2 次成功），不是 Judge。

## 运行信息

| 项 | 值 |
|---|---|
| 代码 | `refactor/memory-api-packages` @ `f1e7c14`（工作区含未提交的 `application.yaml`） |
| conversationId | `p0-baseline-20261129_225246` |
| 时间 | 2026-11-29 22:52:47 → 23:16:14（约 23.5 分钟） |
| 任务 | 与 2026-11-25 验证任务相同 |
| 应用日志 | `benchmark/verify_reviewer16k/app_streaming.log` |
| 消息采集 | `benchmark/verify_reviewer16k/capture_streaming.jsonl`（722 条消息 + end） |

## Reviewer 调用链（Langfuse）

| 时间 | Agent | 模型 | finish | max_tokens | input | output | 说明 |
|---|---|---|---:|---:|---:|---:|---|
| 23:13:55 | Reviewer-Eval | kimi-k3.1-pro | 无 | 16384 | 0 | 0 | 403 额度耗尽，261ms 失败 |
| 23:13:55 | Reviewer-Eval | deepseek-v4.1-flash | STOP | 16384 | 4,289 | 2,709 | 降级成功，19.8s |
| 23:14:15 | Reviewer-Judge | kimi-k3.1-pro | 无 | 16384 | 0 | 0 | 403 额度耗尽，261ms 失败 |
| 23:14:15 | Reviewer-Judge | deepseek-v4.1-flash | **STOP** | **16384** | 5,297 | 5,540 | 降级成功，35.8s，JSON 合法 |

网关日志（`LlmCallLogger`）对应：

```text
callId=88b53e0a... role=plan-agent candidate=primary attempt=1 stream=false latencyMs=518  outcome=error
callId=88b53e0a... role=plan-agent candidate=dashscope-plan-fallback attempt=1 stream=false latencyMs=19788 outcome=success
callId=8f36cc2b... role=plan-agent candidate=primary attempt=1 stream=true  latencyMs=261  outcome=error
callId=8f36cc2b... role=plan-agent candidate=dashscope-plan-fallback attempt=1 stream=false latencyMs=35845 outcome=success
```

## kimi 可用性证据

额度探测（运行结束后）：

```text
HTTP 403
{"error":{"message":"Free quota exhausted. To continue accessing the model on a paid basis,
please add funds or disable the \"use free tier only\" mode in the management console.",
"type":"insufficient_quota","code":"insufficient_quota"}}
```

额度耗尽前（同日 18:12 运行与 canary）：

- 应用内 Planner kimi 流式调用多次成功：56s、49s、70s、83s、55s、50s、65s、46s（`app_streaming.log` 22:53~23:13）。
- 直连 canary（同一 Judge 提示词边界，`max_tokens=16384`）：
  - 5,587-token 输入：kimi 流式 170.0s，`finish=stop`，JSON 合法；
  - 20,600-token 输入：kimi 流式 343.9s，首个事件 1.8s，推理 10,834 tokens，`finish=stop`，JSON 合法。

因此“流式绕开非流式 180s 硬切”的机制已被证明；只差一次额度恢复后的应用内 kimi Judge 现场复现。

## 任务终态（与 Judge 无关）

- 最终报告已生成：文件 `9e0d253ba09844e697f796baeca52d0a`。
- 最后一次复审的确定性完整性检查未通过：`缺少章节：建议`，按 `passed=false` 收尾；属于报告内容/章节契约问题，不是 Judge 调用问题。
- 任务结果文本已如实说明「报告已生成，但最终质量审核未通过」。

## 产物

| 文件 | 说明 |
|---|---|
| `benchmark/verify_reviewer16k/app_streaming.log` | 本轮应用日志 |
| `benchmark/verify_reviewer16k/capture_streaming.jsonl` | STOMP 全量消息（723 行） |
| `benchmark/verify_reviewer16k/new_session_streaming.json` | 会话 observations（6 条） |
| `benchmark/verify_reviewer16k/window_judge.json` | 15:07–15:15 窗口 observations（含 Reviewer 调用分类） |
| `benchmark/verify_reviewer16k/canary_kimi_stream.json` | kimi 流式 canary（5.6k 输入） |
| `benchmark/verify_reviewer16k/canary_kimi_stream_20k.json` | kimi 流式 canary（20.6k 输入） |

## 后续

1. **额度**：给百炼账户充值，或在控制台关闭「仅使用免费额度」后，再复跑一次应用内 Judge；预期 kimi 流式 170~344s 完成、无 180s 硬切。
2. **Planner 偶发 180s 空闲超时**：本轮出现 1 次（重试后成功），属 kimi 首块延迟，不是本次改动引入；如频发可单独调整 `plan-agent` 重试上限或首块超时。
3. 任务报告内容问题（缺「建议」章节）与本次 Judge 改动无关，可另开排查。
