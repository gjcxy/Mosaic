# Reviewer 16k 真实复跑验证（2026-11-29）

## 结论

- `874b7f9 fix(reviewer): 输出上限放宽到 16384` **已通过真实运行验证**：Reviewer-Judge 在 kimi 3×180s 超时后降级 deepseek-v4.1-flash，`max_tokens=16384`、`finish=STOP`、输出为完整合法 JSON，全程无 `LENGTH`。
- 补充 canary：用 2026-11-25 失败 trace 的**同一份 20,600 tokens Judge 输入**直接重放 deepseek-v4.1-flash，`max_tokens=16384` 下输出 **10,203 tokens**（推理 8,508 + 正文 1,694，超过旧 8,192 上限），`finish=stop`，JSON 可解析——直接覆盖了上次的截断场景。
- 本次端到端任务本身按 `passed=false` 失败收尾，原因是**报告内容质量与返修大纲解析失败**（见下文），与 Reviewer 输出上限无关。
- 剩余问题不变：**plan-model Judge 主候选 kimi 仍连续 3×180s 超时**（第 2 项待决）；本次再次复现。

## 环境

| 项 | 值 |
|---|---|
| 代码 | `refactor/memory-api-packages` @ `874b7f9`（工作区含未提交的 `application.yaml` 本地配置） |
| 启动 | `mvn spring-boot:run`，2026-11-29 18:10:33，PID 15664 |
| 模型 | main-agent：qwen-flash；plan-agent：kimi-k3.1-pro → 备用 deepseek-v4.1-flash |
| 基础设施 | pgvector :5433 UP；Redis :6379 UP；LLM 网关 UP；ES 健康检查 DOWN（已知客户端 8.18.8 / 服务端 8.13.4 字段不兼容，检索正常） |
| 内存 | 运行中应用工作集约 422 MB；系统空闲约 3.8 GB |

## 端到端运行

- conversationId：`p0-baseline-20261129_181251`
- 任务：`分析2026年AI对传统程序员岗位的冲击，我想知道为什么网上的人都说计算机寒冬到了，制作出报告。`（与 2026-11-25 验证任务相同）
- 时间：18:12:52 → 18:40:31（约 28 分钟），STOMP 消息 518 条
- Langfuse 分析：77 次 GENERATION，**命中截断信号（LENGTH 或 output>=max_tokens）的调用：0**

### 审核阶段调用

| 时间 | Agent | 模型 | finish | max_tokens | input | output |
|---|---|---|---:|---:|---:|---:|
| 18:25:25 | Reviewer-Eval | kimi-k3.1-pro | STOP | 16384 | 4,468 | 1,477 |
| 18:26:11 | Reviewer-Judge | kimi-k3.1-pro | —（超时） | 16384 | 0 | 0 |
| 18:29:11 | Reviewer-Judge | kimi-k3.1-pro | —（超时） | 16384 | 0 | 0 |
| 18:32:13 | Reviewer-Judge | kimi-k3.1-pro | —（超时） | 16384 | 0 | 0 |
| 18:35:13 | Reviewer-Judge | deepseek-v4.1-flash | **STOP** | **16384** | 5,587 | 5,277 |

deepseek 兜底输出 6,822 字符，完整 JSON（`current_state` + `action`），判定 `passed=false`、`overall_score=35`，并给出修订建议；Reviewer 正常消费该结果并进入返修。

### 任务终态

- 第 1 轮返修后复审仍 `passed=false`：报告重新引用禁止的模拟麦可思材料与未核验数字，缺少任务矩阵、传播机制、条件式情景等主体内容。
- 第 2 轮返修在 Writer 大纲阶段失败：`报告大纲解析失败：模型未返回合法 JSON`，未生成新报告；返修次数达上限，按 `FAILED` 收尾。
- 草稿文件：`5cbbf9cfb2ad4892bc6a576f6b8d70bf`（不可作为正式结论）。

## 16k canary（定向复现上次截断）

- 输入来源：2026-11-25 16:11 trace 中 deepseek-v4.1-flash 的 Reviewer-Judge 原始输入（34,881 字符 / **20,600 prompt tokens**，即上次在 8,192 上限下 `LENGTH` 的那一次）。
- 调用：DashScope OpenAI 兼容端点，`deepseek-v4.1-flash`，`max_tokens=16384`，system/user 按原边界拆分重放。
- 结果：58.4s，`finish_reason=stop`，completion **10,203 tokens**（`reasoning_tokens=8,508` + `text_tokens=1,694`），正文 3,016 字符，JSON 解析成功（`current_state` / `action`）。

上次在 8,192 上限下输出正好停在 8,192（LENGTH）；本次同输入在 16,384 上限下输出 10,203 并正常结束——证明 `874b7f9` 确实覆盖了原故障场景。

## 产物

| 文件 | 说明 |
|---|---|
| `benchmark/verify_reviewer16k/app.log` | 本次应用运行日志 |
| `benchmark/verify_reviewer16k/capture_20261129.jsonl` | STOMP 全量消息（519 行） |
| `benchmark/verify_reviewer16k/trace_analysis.md` | `analyze_langfuse_run.py` 生成的分析 |
| `benchmark/verify_reviewer16k/new_session.json` | 本次会话 Langfuse observations |
| `benchmark/verify_reviewer16k/prev_judge_input.json` | 上次 Judge 原始输入（canary 输入） |
| `benchmark/verify_reviewer16k/canary_reviewer_16k.json` | canary 原始响应 |

## 观察与后续

1. **plan-model 超时（原第 2 项）**：kimi 主候选再次 3×180s 超时，与旧 trace 完全一致；Judge 约 2 万 tokens 输入仍是瓶颈，需决定提高超时 / 压缩审核输入 / 流式 Judge。
2. **本次报告质量失败与 qwen-flash 相关**：main-agent 切到 qwen-flash 后 Writer-Section 单章明显变短（500~1,990 字符，旧 deepseek 为 5,000~10,000 字符），复审输入从 19k 降到 4.5k；大纲 JSON 解析失败也在 qwen-flash 上出现。与 16k 修复无关，可作为独立问题排查。
3. 本次未改代码；应用仍在 8090 运行（PID 15664），如不再复跑可停止以释放内存。
