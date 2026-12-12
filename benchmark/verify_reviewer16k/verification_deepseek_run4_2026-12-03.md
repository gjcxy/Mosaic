# DeepSeek 原生第四轮真实验收（2026-12-03）

## 结论

- ✅ **Pipeline 已跑通**：58 次网关调用全部 DeepSeek primary 成功（main-agent 43、plan-agent 15），无降级/重试/超时。
- ✅ 工具参数解包生效：`current_state` 为空 **0 次**，Planner 正常规划。
- ✅ 弱模型兜底生效：`EvidenceTableNormalizer` 降级 4 行，`报告契约校验失败` **0 次**；报告成功落盘（`e77bf2c3...`），最终 `result` 文本正常送达。
- ❌ 终审 79 分未通过（差 1 分）：残留来源链接与证据分级定义问题，属于内容质量，不再是流程阻塞。
- 任务 `success=false`，但完整走完“采集→分析→撰写→审核→2 轮返修”，并如实列出未通过项。

## 运行信息

| 项 | 值 |
|---|---|
| conversationId | `p0-baseline-20261202_234226` |
| 时间 | 2026-12-02 23:42:27 → 2026-12-03 00:14:05（约 31.6 分钟） |
| 消息数 | 5322 |
| 模型 | plan `deepseek-v4-pro` / agent `deepseek-flash`（原生） |
| 网关 | 58 次全部 primary 成功 |
| 终审 | **79 分，passed=false** |
| 最终报告 | `e77bf2c3fc7a48d2872c7b4ede5a2a8d`（113,399 字符） |

## 本轮验证的修复

1. **工具参数双层包装解包**（`normalizeToolArguments`）：DeepSeek 返回 `{"arguments":"<json 字符串>"}`，之前解析为空导致 Planner 空转；解包后 `current_state/action` 正常。
2. **证据表确定性降级**（`EvidenceTableNormalizer`）：违规「强」行降为「中」并同步正文；本轮降级 4 行，门禁 0 失败。
3. **缺 `current_state` 兼容**（`8b3795e`）：保留为兜底；本轮未触发。

## 最终报告检查

- 必需章节齐全：研究背景、结论（核心结论别名）、关键发现 ×3、不足与风险、建议；共 58 个标题。
- 证据强度表存在且已规范化；正文 `强信源` 出现 0 次；`单一来源` 标注 72 处；`https://` 链接 254 个。
- 证据等级以「中/弱」为主，符合本批二手数据的实际情况。

## 终审未通过项（content，非 pipeline）

最终复审 79 分，阻断性残留：

1. `https://www.199it.com?p=1828849` 畸形 URL 未修正为可点击、可核验的完整 URL；
2. 建议表中「通义灵码」来源被误标为「原始报告未获取」，应为 `https://lingma.aliyun.com/community/use-cases`；
3. 「Sonar」转述条目缺少可核验 URL 或「原始报告未获取」说明；
4. 结论部分对「证据分级」的定义与硬契约不完全一致（强=至少两个独立非转载来源；单一来源标中/弱并注明）。

已达成项：5 个必需章节齐全；国家统计局工资数据已标注「中（官方一手，单一来源，未经交叉核验）」；多数证据表有独立「证据强度」列。

## 观察

- `AgentOutput 参数解析失败` 5 次（Researcher 侧，任务继续）；解包修复解决了 Planner 的空参数，但研究员的嵌套 JSON 仍有少量解析失败，非阻塞。
- 任务耗时 31.6 分钟，主要来自 Writer 多轮流式输出与 DeepSeek v4-pro 的推理/审核。

## 建议

1. 增加**来源链接确定性修复**：识别畸形 URL（如 `?p=` 拼接）并校正/标注，或要求 Writer 只输出采集素材中已有的完整 URL。
2. 修正 Reviewer 对「证据分级定义」的检查口径：把 `ReportContract` 的证据规则注入 Reviewer 上下文（已注入）并让 Judge 以硬契约为准，而不是自行定义。
3. 剩余解析失败可加 Researcher 侧的结构化输出约束（或复用同一参数解包/重试逻辑）。

## 产物

| 文件 | 说明 |
|---|---|
| `benchmark/verify_reviewer16k/app_deepseek_run4.log` | 本轮应用日志 |
| `benchmark/verify_reviewer16k/capture_deepseek_run4.jsonl` | STOMP 全量消息（5323 行） |
| 最终报告 | `D:/tmp/my-manus/e77bf2c3fc7a48d2872c7b4ede5a2a8d` |
