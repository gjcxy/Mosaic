# 全链路追踪问题修复计划

> 依据：`REPAIR.md`（Langfuse 追踪：26 次 LLM 调用 / 476.1K tokens / 27.7 分钟）+ 2026-11-16 代码逐条核查
> 状态：全部阶段完成（2026-11-16）—— 阶段 1-7 已提交，阶段 8 文档同步本次完成；各阶段定向测试通过
> 范围：Agent 链路、上下文装配、截断可见性、token 预算、审核与交付语义
> 非目标：不改多智能体总体架构；不引入独立服务/MQ；不做分布式限流/熔断

## 1. 核查结论（先对齐事实）

REPAIR.md 的 9 条根因中，6 条方向成立，2 条是二手记录整理的误判；P2 的 3 条只有 `resultStep` 成立。修复计划必须以代码事实为准，不能按报告原方案直接改。

| # | 报告根因 | 核查结论 | 处理 |
|---|---|---|---|
| 1 | Researcher 历史"共享 + 有界 + 异步写" | ❌ 代码不存在共享历史；每个子任务是 prototype Agent + 局部 `inputList`；工作记忆写 Redis 是同步的 | 不做"历史分区/同步写"改造；症状按第 3 节重新归因 |
| 2 | 五层截断且不传递 | ✅ 方向成立，但第 1 层有总上限标记；第 3 层实际是 600 字节/份（约 200 汉字） | 纳入 P0：截断可见化 + 单位统一 |
| 3 | Writer 一次性生成被 max_tokens 截断 | ✅ 机制成立；`GenerationBaseAgent` 完全不检查 `finishReason`，截断静默 | 纳入 P0 |
| 4 | 审核接口契约不一致 | ❌ 机器评估只是参考分，结构化审核才是返回给 Planner 的契约 | 不做"统一双通道"；改修 Planner 的 20/400 字节视野 |
| 5 | 审核输入去标签化，CSS 保留 | ✅ 已用 Hutool 5.8.44 实测：标签剥掉，`<style>` 文本保留 | 纳入 P1 |
| 6 | "推定完整"危险假设 | ✅ 代码无 HTML 闭合/章节齐全检查；审核通过标准未列"截断/缺章" | 纳入 P0/P1 |
| 7 | `done.text` 语义冲突 | ✅ 提示词要求"完整传入"，未声明文件引用也算完整交付 | 纳入 P1 |
| 8 | Planner 全盘信任链 | ✅ 成立且更严重：Planner 只看 20/400 字节；失败结果可能被判 DONE | 纳入 P0 |
| 9 | 上下文浪费 Token | ✅ 成立；主因是 ReAct 历史 append-only 重放 + 工具结果条数无上限，不是"跨子任务串扰" | 纳入 P0 |
| P2 | 超时重试未纳入可观测 | ❌ 网关每次 attempt 都有计数、日志与独立 observation | 不改；只补 token 维度 |
| P2 | Tavily 返回 null 防空 | 🟡 `results()` 已防空，`query()` 本身为 null 仍会 NPE（被 catch 成失败文案） | P2 小修 |
| P2 | `resultStep` 语义统一 | ✅ 当前总是多 1（`currentStep` 是下一步指针） | P2 小修 |

### 1.1 报告本身需要同步的文档项

- 根因 9 的量化仍写"26 × 1.5 万 = 39 万"，与实际 **476.1K** 不一致；应改为实际值，并从 Langfuse 拆分 input/output。
- 第五节末尾 `304-305` 与 `306-307` 两行完全重复，实际只新增了"成本可优化空间明确"一行。
- 第三节标题仍是"8 个根因清单"；第四节修复汇总缺根因 9 的措施；第七节结论仍说"两件事"。
- 建议在根因 1/4 旁加"代码核查修正"注记，避免后续按误判方案施工。

## 2. 修复原则

1. **先让问题可见，再让生成变好**：截断、失败、未完成必须先有显式信号，否则分章节/加预算都只是换一种静默方式。
2. **确定性检查不交给 LLM**：HTML 是否闭合、章节是否齐全、文件是否存在，用代码判断；LLM 只做内容质量。
3. **统一单位**：`StrUtil.truncateUtf8` 的限制是 **UTF-8 字节**，代码注释/常量却按"字符"写。所有预算、截断、日志统一到字符或 token，避免 20 字节 ≈ 5 个汉字的隐性损失。
4. **预算优先压历史，不压单条**：`SearchTool` 单条已截 500 字节；更大的浪费是每步重发全部历史。先做 ReAct 历史预算，再考虑单条摘要化。
5. **行为变更加开关**：Writer 分章节、Reviewer 结构化提取、完整性硬门禁都先加配置开关，默认可灰度。
6. **失败不晋升**：任何子任务失败、`done.success=false`、报告不完整，都不得按 `SUCCEEDED` 收尾/写长期记忆。

## 3. 工作流与任务拆分

### 工作流 A（P0）：截断可见性与交付完整性

#### A1. `GenerationBaseAgent` 检测 `finishReason=length`

**问题**：Analyst/Writer/Reviewer 走 `GenerationBaseAgent`，只取 `.content()`，从不看 `finishReason`；Writer 截断的 HTML 会原样落盘。

**改动**：
- 非流式：改为 `.call().chatResponse()`，读取 `response.getResult().getMetadata().getFinishReason()`。
- 流式：在 `CancellableStreamCollector.consume` 中记录每个 chunk 的 `finishReason`（最后一个有效值）。
- 新增 `LlmOutputTruncatedException`（携带已生成文本与 agent 名称）。
- 子类行为：
  - `WriterNode`：捕获后**不按完整报告落盘**；可保存 `partial` 文件并返回明确的失败结果（或抛给 Planner 重规划）。不得推送"报告已生成"。
  - `ReviewerNode`：审核 JSON 被截断时不得返回给 Planner，按审核失败处理。
  - `AnalystNode`：在结果末尾追加 `[输出达到上限，分析未完成]` 标记，供 Writer/Planner 识别。

**文件**：
- `src/main/java/com/xtfcg/orchestraresearch/agent/GenerationBaseAgent.java`
- `src/main/java/com/xtfcg/orchestraresearch/agent/node/WriterNode.java`
- `src/main/java/com/xtfcg/orchestraresearch/agent/node/ReviewerNode.java`
- `src/main/java/com/xtfcg/orchestraresearch/agent/node/AnalystNode.java`
- 新增 `src/main/java/com/xtfcg/orchestraresearch/agent/LlmOutputTruncatedException.java`

**验收**：mock 返回 `finishReason=length` 时，Writer 不产生"成功"结果；Reviewer 不返回 passed；测试覆盖流式/非流式。

#### A2. 报告完整性确定性检查

**问题**：Reviewer 基于纯文本"推定完整"；没有任何代码检查 HTML 闭合与章节齐全。

**改动**：
- 新增 `ReportCompletenessChecker`（放在 `agent/review/` 或 `agent/node/support/`）：
  - HTML 以 `<!doctype`/`<html` 开头、以 `</html>` 结尾（允许空白）。
  - 必需章节存在：研究背景、核心结论、关键发现、不足与风险、建议（标题文本匹配，配置化）。
  - 文件非空、字符数超过下限。
- Reviewer 前置调用：
  - 不通过时**不调用 LLM**，直接返回结构化失败 JSON（`quality_check.passed=false` + 缺失项），Planner 按返修逻辑处理。
  - 通过时把"完整性检查通过"作为机器评估参考注入审核提示词。
- `PlannerNode.done` 收尾时，若子任务链中存在 writer 报告 UUID，再跑一次检查；不完整且 `success=true` 时拒绝 done 并反馈缺失项（只拒绝一次，防循环）。
- 配置：`xtfcg.ai.report.required-sections`、`xtfcg.ai.report.min-chars`、`xtfcg.ai.report.completeness-enabled`。

**文件**：
- 新增 `src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportCompletenessChecker.java`
- `ReviewerNode.java`、`PlannerNode.java`、`application.yaml`

**验收**：截断 HTML（缺 `</html>` 或末章）时 Reviewer 直接判不通过；完整 HTML 通过。

#### A3. 上下文截断写入显式标记

**问题**：`PlannerNode.buildContext` 的 `StrUtil.truncateUtf8(...)` 只截断、不说明；`MAX_CONTEXT_CHARS` 超限只追加一个笼统的"…[上下文已截断]"。

**改动**：
- 新增 `truncateWithMarker(content, limit, agent, subTask, originalLength)`，输出形如：
  `…[已省略：researcherAgent「技术进展」超出限制，原文 8,432 字，仅保留前 600 字节]`
- `buildContext` 的总上限被触发时，记录是哪个节点、哪一段被截，追加到 marker。
- `latestBatchSummary`、`strInStatus` 的截断也要带标记（或改为读取节点摘要，见 B3）。
- **单位统一**：把 `truncateUtf8` 改为按字符的 `StrUtil.maxLength`，或把常量改名为 `*_BYTES` 并在注释中写清；建议按字符统一，token 预算另用 `TokenEstimator`。

**文件**：
- `PlannerNode.java`
- 新增 `src/main/java/com/xtfcg/orchestraresearch/agent/ContextTruncation.java`（工具方法）
- `application.yaml`（如需配置）

**验收**：任何被截断的材料，下游 prompt 中都能看到"谁、被截了多少"。

#### A4. 审核输入结构化提取（P1，但建议与 A2 一起评审）

**问题**：`ReviewerNode` 用 `HtmlUtil.cleanHtmlTag`，标签全丢、CSS 全留。

**改动**：
- 新增 `HtmlReportTextExtractor`：
  1. 删除 `<style>...</style>`、`<script>...</script>` 整段；
  2. 块级标签（h1-h6/p/li/tr/table/div/section）转换成换行/标题前缀；
  3. 表格保留为 Markdown 行；
  4. 其余标签剥掉，压缩连续空白。
- 输出 Markdown 风格文本，保留"标题层级"供审核判断格式。
- 可选：若引入 jsoup 更稳；不引入则用正则实现，覆盖当前 Writer 产出的 HTML 结构即可。

**文件**：
- 新增 `src/main/java/com/xtfcg/orchestraresearch/agent/review/HtmlReportTextExtractor.java`
- `ReviewerNode.java`

**验收**：审核输入中不再出现 `:root { --bg: ... }`；标题层级可见；token 估算明显下降。

### 工作流 B（P0）：Token 与上下文预算

#### B1. ReAct 历史 token 预算（收益最大）

**问题**：`ReActBaseAgent.agentOutput` 每步把完整 `actionResult` 追加进 `inputList`，循环从不裁剪；第 k 步会重发前 k-1 步全部工具结果。报告观察到的 8K → 29,489 input token 就是这个机制。

**改动**：
- 在 `ReActBaseAgent.callingLLM` 前调用 `ensureHistoryBudget(inputList)`。
- 新增配置：
  - `xtfcg.ai.react.history-token-budget`（默认 12000）
  - `xtfcg.ai.react.keep-recent-steps`（默认 2）
- 超预算时：
  - 保留 SystemMessage、初始任务 UserMessage、记忆栅栏、当前状态消息；
  - 从最旧的"行动结果" UserMessage 开始替换为单行摘要（保留前 200 字符 + `[历史观察已压缩]`），或删除并插入一条汇总说明；
  - 保留最近 N 步原文；
  - 记录压缩前后的 `TokenEstimator.estimate` 日志。
- 注意：不要破坏 assistant tool call + ToolResponseMessage 的配对；只压缩其后的行动结果 UserMessage。

**文件**：
- `ReActBaseAgent.java`
- `src/main/java/com/xtfcg/orchestraresearch/config/ReActConfig.java` 或新增配置类
- `application.yaml`

**验收**：构造 6 步、每步大结果的 mock 调用，压缩后估算 token 不超过预算；最近 2 步与 system/task 保留。

#### B2. 工具结果条数与内容上限

**问题**：`SearchTool` 返回结果列表无条数上限；单条 content 已截 500 字节，但所有条数 × 所有历史轮次仍会放大。

**改动**：
- `SearchTool`：新增 `max-results`（默认 5）、`content-bytes`（默认 500，可降到 300）；按 URL 去重。
- `RagTool`：`topK` 硬上限 5。
- 在返回文本头部标注"已返回 N 条（最多 M 条）"。

**文件**：
- `SearchTool.java`、`RagTool.java`、`application.yaml`

**验收**：mock Tavily 返回 20 条时只输出 5 条；RagTool 传 20 时最多 5 条。

#### B3. Planner 视野修复（根因 4/8 的真正修复）

**问题**：`latestBatchSummary` 截 400 字节、`strInStatus` 截 20 字节，Planner 看不到 `quality_check.passed`、返修建议和完整的最新结果。

**改动**：
- 给 `SubTaskNode` 增加 `summary` 字段（不超过 1000 字符），由 `executeNode` 在结果写回时生成：
  - Reviewer：从审核 JSON 提取 `passed`、`overall_score`、`summary`、前 2 条 `revision_suggestions`；
  - 其他 Agent：结果前 1000 字符 + 截断标记。
- `latestBatchSummary` 使用 `summary`；`strInStatus` 使用 `summary` 的前 200 字符（而不是 20 字节）。
- 预算：Planner 每轮多约 1-2K 字符，可接受；如不够再按 B1 的预算机制处理。
- 这样根因 4 的"审核契约"问题自然消失：Planner 能稳定读到 passed 与返修建议。

**文件**：
- `PlannerNode.java`

**验收**：Reviewer 结果中的 `passed` 与建议在 Planner 下一轮输入中可见；不依赖 400 字节截断。

#### B4. 失败状态与 `done.success` 修正

**问题**：
- `BaseAgent.solveTask` 对异常返回 `"[AgentName]:message"`，`resultStatus` 只识别几个前缀，Writer/Analyst/Reviewer 的失败会被判为 DONE。
- `PlannerNode.done` 解析了 `success` 但只打日志；`ReActBaseAgent.finishMemory` 始终按 `SUCCEEDED` 晋升。

**改动**：
- `BaseAgent` 增加 `failed` 标志（异常路径置位）与 `isFailed()`；`PlannerNode.executeNode` 优先按该标志判 `FAILED`。
- `resultStatus` 增加 `[AgentName]:` 前缀识别作为兜底。
- `PlannerNode.done` 保存 `doneSuccess`；`ReActBaseAgent` 暴露可覆盖的 `taskStatus()`，`PlannerNode` 在 `success=false` 时返回 `FAILED`（或新增 `PARTIAL`，视 `TaskStatus` 契约而定）。
- `done` 被完整性检查拒绝时给出明确反馈，并限制拒绝次数（默认 1 次），防止无限循环。
- 失败/部分完成的任务不触发长期记忆晋升，短期记忆只记录"未完成"摘要。

**文件**：
- `BaseAgent.java`、`ReActBaseAgent.java`、`PlannerNode.java`
- `memory/api/shared/TaskStatus.java`（仅在确实需要 PARTIAL 时改）

**验收**：模拟 Writer 抛异常，子任务状态为 FAILED；`done.success=false` 的任务不被标记 SUCCEEDED、不晋升。

#### B5. Token 可观测性（与 B1 同批）

**问题**：只有 `ReActBaseAgent` 打印 `Usage.getTotalTokens()`；Analyst/Writer/Reviewer 不记录；本地指标无 token。

**改动**：
- `GenerationBaseAgent` 在阻塞/流式结束读取 `Usage`，日志记录 `agent / input / output / total`。
- 网关增加 `LlmTokenCounter`（input/output/total，进程级），`WebSocketServiceImpl` 任务结束时随调用次数一起打印。
- `LlmMetrics` 增加 `llm.gateway.tokens`（标签只含 role/candidate/type，低基数）。
- 重试/降级路径在 token 日志中带 `attempt` / `candidate`，便于核算"失败尝试浪费的 token"。

**文件**：
- `GenerationBaseAgent.java`、`DefaultLlmGateway.java`、`LlmMetrics.java`
- 新增 `LlmTokenCounter.java`、`WebSocketServiceImpl.java`

**验收**：一次任务结束后日志能给出 input/output/total；Langfuse 数字与本地日志可对账。

### 工作流 C（P1/P2）：审核与写作语义

#### C1. 审核通过标准补充"完整性"

- `QualityReviewerPrompt.txt`：
  - 阻断性问题增加"报告被截断/缺章/结尾突兀/无法确认完整性"。
  - 明确"无法核验时不得推定完整，必须 passed=false 或标注待确认"。
- 与 A2 的确定性检查配合：确定性检查失败时不进入 LLM 审核。

**文件**：`src/main/resources/prompts/reviewer/QualityReviewerPrompt.txt`

#### C2. `done.text` 语义显式声明

- `ResearchPlannerSystem.txt` 补充：
  - 最后一个子任务若已外置为文件，`done.text` 传文件 ID + 链接即视为完整交付；
  - 必须列出"未完整交付/未核验"的部分；
  - 交付不完整时 `success=false`。
- 与 B4 的 `done.success` 代码守卫配合。

**文件**：`src/main/resources/prompts/planner/ResearchPlannerSystem.txt`

#### C3. Writer 分章节生成（P2，最后做）

前置条件：A1（截断检测）+ A2（完整性检查）已上线，否则分章节也会静默截断。

- 两阶段生成：先输出章节大纲，再逐章生成 body 片段，最后拼进统一 HTML 骨架（CSS 只生成一次）。
- 配置开关 `xtfcg.ai.writer.sectioned-enabled`，默认关闭；先用一次真实任务 canary。
- 每章结束校验长度与闭合；任一章失败则整份报告标记失败，不落盘为完整报告。
- 客户端流式体验：各章共用同一 `streamId`，前端看起来仍是连续输出。

**文件**：`WriterNode.java`、`prompts/writer/*`、`application.yaml`

#### C4. `resultStep` 修正（P2）

- `PlannerNode.executeNode` 改为 `Math.max(1, base.getCurrentStep() - 1)`，或在 `ReActBaseAgent` 增加 `consumedSteps()`。
- 更新 Planner 提示词对 `resultStep` 的描述（如仍写"实际消耗步骤"）。
- 加一条单元测试：1 步 done → resultStep=1；maxStep 耗尽 → resultStep=maxStep。

#### C5. Tavily `query()` 空值（P2）

- `SearchTool`：`var response = tavilySearchService.query(query); if (response == null) return "网络搜索无响应，请重试";`
- 加一个 mock 返回 null 的单元测试。

## 4. 测试计划

遵循"只跑受影响模块"原则，不跑全量 `mvn test`。

| 工作流 | 定向测试 |
|---|---|
| A1 | `GenerationNodeTest`、`GenerationBaseAgentStreamTest`、`ReviewerNodeTest` |
| A2 | 新增 `ReportCompletenessCheckerTest`、`ReviewerNodeTest`、`PlannerNodeTest` |
| A3/B3 | 新增 `PlannerContextTruncationTest`、`PlannerNodeTest` |
| A4 | 新增 `HtmlReportTextExtractorTest`、`ReviewerNodeTest` |
| B1 | 新增 `ReActHistoryBudgetTest`、`ReActBaseAgentMemoryTest` |
| B2 | `ResearcherNodeTest`、新增 `SearchToolTest`/`RagToolTest` |
| B4 | `PlannerNodeTest`、`PlannerParallelExecutionTest`、`DefaultTaskMemoryCoordinatorTest` |
| B5 | `LlmGatewayTest`、`GatewayStreamingTest`、`LlmMetricsTest` |
| C1/C2 | `PromptManagementTest` + 人工 prompt diff |
| C3 | `GenerationNodeTest`、新增 `WriterSectionedTest` |
| C4 | `PlannerNodeTest` |

建议命令示例：

```bash
mvn -q -Dtest=GenerationNodeTest,GenerationBaseAgentStreamTest,ReviewerNodeTest,PlannerNodeTest,PlannerParallelExecutionTest,ResearcherNodeTest test
mvn -q -Dtest=ReportCompletenessCheckerTest,HtmlReportTextExtractorTest,ReActHistoryBudgetTest,PlannerContextTruncationTest test
```

## 5. 验收标准

1. **截断可见**：任何 max_tokens 截断 / 上下文截断都在下游 prompt 或结果中留下明确标记；Writer 不再把截断 HTML 当完整报告推送。
2. **完整性可判定**：缺 `</html>`、缺必需章节、文件不可读时，Reviewer 直接判不通过；完整报告正常通过。
3. **Planner 能核验**：审核 JSON 的 `passed`、`overall_score`、返修建议在 Planner 下一轮输入中可见；done 前能做文件/章节检查。
4. **失败不晋升**：子任务异常、`done.success=false`、报告不完整，均不按 SUCCEEDED 收尾/写长期记忆。
5. **Token 可控**：6 步 Researcher 的 input token 不再随步数无界增长；单次任务结束后日志能给出 input/output/total；SearchTool 单次最多 5 条。
6. **回归**：现有定向测试通过；新增测试覆盖以上行为；README 与 REPAIR.md 同步更新。

## 6. 实施顺序与提交拆分

| 阶段 | 内容 | 预估 |
|---|---|---|
| 1 | A1 + B4（截断检测 + 失败状态/`done.success`） | 1-1.5 天 |
| 2 | A2 + C1（完整性检查 + 审核标准） | 1-1.5 天 |
| 3 | B1 + B2 + B5（ReAct 预算 + 工具上限 + token 观测） | 1.5-2 天 |
| 4 | A3 + B3（截断标记 + Planner 视野） | 1 天 |
| 5 | A4 + C2（审核输入结构化 + done.text 语义） | 1 天 |
| 6 | C4 + C5（resultStep + Tavily 空值） | 0.5 天 |
| 7 | C3（Writer 分章节，开关灰度） | 2 天 |
| 8 | 文档同步（REPAIR.md / README / STATUS.md） | 0.5 天 |

建议每个阶段一次提交，提交信息用中文短句；行为变更的开关默认保守（完整性检查可先 warn-only 一个版本）。

## 7. 风险与回滚

| 风险 | 应对 |
|---|---|
| 历史压缩误删关键数据 | 保留最近 N 步 + 系统/任务；压缩只替换旧观察；加开关与压缩前后 token 日志 |
| 完整性检查误判（章节标题变体） | 必需章节配置化；先用 warn-only，确认无误再硬门禁 |
| Reviewer 结构化提取改变审核口径 | 加开关；先对同一份报告做 A/B，比较 passed 与建议 |
| Planner 看不到 passed 导致返修循环 | B3 保证 passed/建议可见；done 拒绝次数上限 1 |
| 分章节写作引入前后不一致 | 章节共享大纲与数据摘要；最后加一次一致性检查；开关灰度 |
| token 指标高基数 | 只打 role/candidate/type，不打 taskId/prompt |
| 失败状态改动影响记忆晋升 | 只对明确失败/部分完成跳过晋升；现有成功路径不变 |

## 8. 明确不做

- 不按根因 1 的"历史按 taskId+groupId 分区 / 工具结果同步写"改造：当前历史本来就是每个子任务独立、同步写。
- 不做"双通道输出结构统一"：机器评估与结构化审核职责不同，统一反而丢失参考信息；问题在 Planner 的 400 字节截断。
- 不把完整性判断交给 LLM。
- 不先做 `readRawData(id)` 工具；先用历史压缩 + 结果条数上限拿到大部分收益，再评估是否需要原文落盘。
- 不在本轮引入分布式限流/熔断/跨实例 token 统计。

## 9. 落地记录（2026-11-16）

| 阶段 | 内容 | 提交 |
|---|---|---|
| 1 | A1 + B4：截断检测、失败状态、`done.success` | `bc9d1be` |
| 2 | A2 + C1：完整性确定性检查、审核阻断标准 | `b916e57` |
| 3 | B1 + B2 + B5：ReAct 历史预算、工具上限、token 观测 | `3456a67` |
| 4 | A3 + B3：截断标记、Planner 摘要视野 | `e4a4aad` |
| 5 | A4 + C2：审核输入结构化、done.text 语义 | `6f122bc` |
| 6 | C4 + C5：resultStep、Tavily 空值 | `7de30ee` |
| 7 | C3：Writer 分章节（默认关闭） | `62754de` |
| 8 | 文档同步（REPAIR.md / README / STATUS.md） | 本次提交 |

验证基线：各阶段定向用例均通过；完整清单见各阶段实施说明与测试类名。

