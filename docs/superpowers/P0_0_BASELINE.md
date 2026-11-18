# P0-0 基线报告（2026-11-18）

> 任务：`分析 2025-2026 年 AI 发展状况，解释发展迅速的原因，制作成报告`
> 基线运行：attempt 2 · `conversationId=p0-baseline-20261118_223233` · 22:32:33–23:09:14
> 代码基线：`refactor/memory-api-packages` @ `757ee03`（流式超时修复）+ 本地未提交配置
> 结论：**召回数据可用；报告完整性检查未通过**（缺「关键发现」「不足与风险」标题），报告缺陷单独记录，P0-0 以召回基线收口。

---

## 一、运行配置

| 项 | 本次运行值 | 说明 |
|---|---|---|
| 执行模型（main-agent primary） | `qwen3.8-flash` | DashScope OpenAI 兼容端点 |
| 规划模型（plan-agent primary） | `kimi-k3` | 403 免费额度耗尽，实际降级 |
| 规划备用（plan fallback） | `deepseek-v4.1-flash` | 15 次成功，1 次 180s 非流式错误 |
| 执行备用（main fallback） | `glm-5.3`（运行时） | 42 次成功，1 次错误；当前工作区已改为 `qwen3.8-max-0902`，与本次运行不一致 |
| 嵌入模型 | `qwen3.7-text-embedding-flash`（1024 维） | 12 个知识块已原地重嵌入 |
| 流式块间空闲超时 | `180000ms`（所有候选） | 本次运行 0 次触发 |
| Writer | `sectioned-enabled=true` | 分章节生成，2 次拼装完成 |
| ES | 8.13.4 :9201 | 健康检查 DOWN（客户端 8.18.8 缺 `unassignedPrimaryShards`），检索正常 |
| 知识库 | pgvector 12 块 + ES 12 条 | 5 篇内置文档 |

> 配置差异：本次为获得完整报告，运行前将 `sectioned-enabled` 设为 `true`、候选 `timeoutMs` 设为 `180000`。这两项均为工作区改动，**未提交**；已提交的流式超时修复默认值为 60s。

---

## 二、三次运行对照

| 指标 | 旧 trace（2026-11-16） | attempt 1（60s，整篇） | attempt 2（180s，分章节，基线） |
|---|---:|---:|---:|
| 调用次数 | 26 | 61 | 102（网关 141 次尝试） |
| input | 279,049 | 454,439 | 589,685 |
| output | 89,459 | 127,069 | 227,731 |
| total | 368,508 | 581,508 | 817,416 |
| 墙钟 | 1662.6s | 1062.1s | 2200.6s |
| 网关降级成功 | — | 18 次 | 57 次（42 main + 15 plan） |
| 流式空闲超时 | 旧代码会无限挂起 | 1 次（60s） | 0 次 |
| 报告完整性 | 未做确定性检查 | 失败（只有第四至八章） | 失败（缺 2 个标题） |
| `done.success` | true | false | false |

> 旧 trace 的 token 来自 Langfuse v2 observations（26 条 generation）；attempt 1/2 来自任务收尾日志与 `/actuator/metrics/llm.gateway.tokens`。本次分析时 Langfuse API 不可达（http=000），未使用新 trace 数据。

---

## 三、调用与失败分布（attempt 2）

| role | candidate | outcome | 次数 |
|---|---|---|---:|
| main-agent | primary | error | 31 |
| main-agent | primary | cancelled | 27 |
| main-agent | dashscope-main-fallback | success | 42 |
| main-agent | dashscope-main-fallback | error | 1 |
| plan-agent | primary | error | 12 |
| plan-agent | primary | cancelled | 12 |
| plan-agent | dashscope-plan-fallback | success | 15 |
| plan-agent | dashscope-plan-fallback | error | 1 |

- 主模型流式失败/取消占比高（58/141），备用非流式通道承担了主要生成：单次 100-145s，累计约 1972.6s。
- plan-agent primary 的 12 次 error 均为 kimi-k3 403（AUTH），按设计降级到 deepseek-v4.1-flash。
- 一次 180s 非流式错误发生在 plan fallback；流式 `timeoutMs` 不覆盖非流式调用。
- ReAct 步骤：29 条 step 日志、4 个连续段，累计 token `[39,524, 272,981, 51,605, 65,837]`；272,981 段为本次最大上下文。

---

## 四、召回指标

### 网络搜索 Query

| 指标 | attempt 1 | attempt 2（基线） |
|---|---:|---:|
| query 总数 | 55 | 37 |
| 去重后 | 55 | 37 |
| 重复 query（同线程 Jaccard≥0.8） | 0% | 0% |
| 词数中位数 | 11 | 7 |
| >15 词 query | 6 | 0 |
| Tavily 返回记录 | 55 次 | 37 次 |
| 网络搜索失败/无响应/无结果 | 0/0/0 | 0/0/0 |
| NPE | 0 | 0 |

### 知识库检索

| 指标 | attempt 2 |
|---|---:|
| KB 检索次数 | 3 |
| 命中总数 | 13 |
| 平均命中 | 4.3 |
| 相关文档（AI_industry_trend_2026）出现 | 5 次 |
| 噪声文档出现（agent_research_paper / ai_research_assistant_product / tavily_rag_guide / spring_boot_coding_standards） | 7 次 |
| 估噪声率 | **7/12 ≈ 58%** |

- 噪声文档仍在每次检索中反复出现，与旧 trace 的 50-60% 基本一致；P1-4（阈值/标签/语料治理）仍有必要。
- 注意：噪声率按“命中文档标题出现次数”估算，样本仅 3 次 KB 检索，需 P0-1 块级标注后复核。

---

## 五、问题复现清单（对应 RECALL_ISSUE）

| 编号 | 问题 | 本次结论 | 证据 |
|---|---|---|---|
| 问题 1 | Query 堆词 | **未复现（本次样本）**：中位 7 词，>15 词 0 | 37 条 query；可能是 Planner 拆分/重采的影响，仍需固定规则与 P0-1 复核 |
| 问题 2 | KB 噪声 | **仍复现**：约 58% | 3 次 KB 检索中噪声文档反复出现 |
| 问题 3 | 重复搜索/覆盖度失效 | **未复现（Jaccard 口径）** | 同线程重复 query 0%；但 Planner 因失败重采过，口径较粗 |
| 问题 4 | Query 过长导致 Tavily 空/NPE | **未复现** | >15 词 0；空响应/NPE 0 |
| 问题 5 | 跨子任务历史串扰 | **不成立** | 见 REPAIR.md 根因 1 与 RECALL_ISSUE 问题 5 |
| 问题 6 | 指标饱和 | **仍存在** | 仍为 18 题 benchmark；P0-1 未完成 |

---

## 六、新发现与 backlog

### 1. 流式挂死修复有效，但非流式仍无统一超时

- 180s 流式空闲超时本次 0 次触发；旧代码的 51 分钟静默挂死不再发生。
- 一次 180s 错误发生在 **非流式** plan fallback（`stream=false`）；`timeoutMs` 只作用于流式 Flux。非流式调用仍依赖底层 HTTP 客户端超时，建议后续单独补充（注意不能简单用 60s 总超时，备用通道单次正常生成需要 100-145s）。

### 2. 分章节写作生效，但章节标题未对齐 required-sections

- `分章节报告拼接完成` 出现 2 次，最终产出单文件报告。
- 最终报告 `<h2>`：摘要与研究背景 / 发展状况·技术线 / 发展状况·产业线 / 加速发展原因 / 风险瓶颈 / 结论与展望。
- `ReportCompletenessChecker` 仍判缺「关键发现」「不足与风险」；`done.success=false`，任务以“未完全达成质量标准”收尾。
- 根因方向：Planner/Writer 的章节命名与 `xtfcg.ai.report.required-sections` 不一致；建议让分章节大纲显式使用 required-sections 的四个标题，或在 Planner 的修复轮次强制改名。属于报告交付问题，不影响召回数据。

### 3. 主模型流式失败率高，基线成本被放大

- main-agent primary 31 error / 27 cancelled；plan-agent primary 12 error（kimi 403）/ 12 cancelled。
- 备用通道 42 + 15 次成功，累计 latency 约 1972.6s + 293.6s，导致 2200.6s 墙钟和 817k token。
- 建议后续单独排查主模型流式失败原因（429/5xx/网络），并在基线报告中标注“成本含重试/降级”。

### 4. 环境差异

- 嵌入模型已换为 `qwen3.7-text-embedding-flash`，向量通道与旧 trace 的 `embedding-3` 不可直接对比。
- ES 健康检查 DOWN 是客户端 8.18.8 / 服务端 8.13.4 的字段不兼容，全文与混合检索正常。
- 运行时的 main fallback 为 `glm-5.3`；当前工作区已改为 `qwen3.8-max-0902`，下次运行前需确认目标配置。

---

## 七、验收状态

| P0-0 验收项 | 结果 |
|---|---|
| 重跑同一任务并产出报告 | ✅ 任务收到 end 哨兵，报告文件可打开 |
| 报告完整性检查通过 | ❌ 缺「关键发现」「不足与风险」标题，`done.success=false` |
| 新旧对照表 | ✅ 本文件第二节 |
| 仍复现问题清单 | ✅ 本文件第五节 |
| 召回数据可用于后续优化 | ✅ 37 条 query、3 次 KB 检索、噪声/重复/长度指标 |

**结论：P0-0 以“召回基线可用、报告完整性未通过”收口；报告标题对齐作为独立 backlog，不阻塞 P0-1。**

---

## 八、产物

| 文件 | 说明 |
|---|---|
| `benchmark/p0_0/app_run.log` | attempt 2 应用日志 |
| `benchmark/p0_0/capture_20261118_223233.jsonl` | attempt 2 WebSocket 全量消息 |
| `benchmark/p0_0/analysis_attempt2.md` | 自动分析输出 |
| `benchmark/p0_0/report_attempt2.html` | attempt 2 最终报告 |
| `benchmark/p0_0/app_run_60s_215805.log` | attempt 1 应用日志 |
| `benchmark/p0_0/capture_attempt1_215805.jsonl` | attempt 1 消息 |
| `benchmark/p0_0/report_attempt1_first_half.html` / `report_attempt1_final.html` | attempt 1 前后半稿 |
| `benchmark/p0_0/threaddump_204524.txt` / `threaddump_after_cancel.txt` | 流式挂死线程栈 |
| `benchmark/p0_0/old_trace_raw_2026-11-16.json` / `old_trace_summary_2026-11-16.json` | 旧 trace 数据 |
