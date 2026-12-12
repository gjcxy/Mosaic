# DeepSeek 原生模型真实验收（2026-12-02）

## 结论

- ✅ 配置与传输层正常：`agent-model=deepseek-flash`、`plan-model=deepseek-v4-pro`，50 次网关调用**全部 primary 成功**，无降级/重试/超时。
- ❌ 任务仍未产出报告：Writer（deepseek-flash）反复把证据表中自述「单一来源/同源转载」的行标为「强」，被 P0 门禁拦截；任务最终 `success=false`，没有报告文件。
- ⚠️ 首轮暴露 Planner `current_state` 为空导致空转（17 次），已加兼容：缺 `current_state` 但有 action 时继续执行；第二轮未再触发该分支。

## 运行一（修复前）

- conversationId：`p0-baseline-20261202_223909`
- 时间：22:39:10 → 22:47:14，13 条消息
- 现象：3 个采集完成后，Planner 连续 16 次返回 `current_state` 为空的 AgentOutput；代码直接丢弃整轮 action，循环到步数上限，`result.text=null`，无报告。
- 根因：DeepSeek 的 ReAct 工具调用省略 `current_state`；原实现 `status == null` 时只提示重试、不执行 action。

### 兼容修复

- `ReActBaseAgent.agentOutput`：`current_state` 缺失但 `action` 存在时，合成默认状态并继续执行；两者都缺失才重试。
- 新增 `ReActMissingStatusTest`；ReAct 回归 19 绿。
- 在 `processResponse` 增加原始 `AgentOutput` 参数日志（仅 status 为空时），便于后续诊断。

## 运行二（修复后）

- conversationId：`p0-baseline-20261202_225304`
- 时间：22:53:04 → 23:07:20（约 14 分钟），2842 条消息
- 网关：50 次调用全部 primary（main-agent 44 次、plan-agent 6 次），无 fallback/重试
- 终态：`规划完成，success=false`；**无 `result` 消息、无报告文件 ID**
- 门禁：41 条「报告契约校验失败」日志，原因全部是 `证据强度表第 N 行标「强」但行内自述单一来源或同源转载`
- `current_state 为空但 action 存在`：0 次（本轮未触发兼容分支）
- `AgentOutput 参数解析失败`：4 次（Researcher 侧，任务继续）

## 根因分析

1. **Writer 模型能力/遵从性**：`deepseek-flash` 在证据表里持续保留「强 + 单一来源/同源转载」的矛盾行，违反 P0 硬契约；门禁行为正确，但 Writer 多轮修订仍改不干净。
2. **没有报告落盘**：每次 Writer 契约校验失败都在保存前抛出，因此整轮没有可审核/可交付报告。
3. **收尾不完整**：Planner 最终 `done(success=false)`，但 capture 中没有 `result` 消息（done text 为空或被过滤），客户端只收到 end。
4. **修复是否必要**：运行二未触发 `current_state` 兼容分支；首轮的空转可能是模型瞬时行为，但兼容逻辑保留（成本低、可防同类模型）。

## 建议

1. **Writer 改用 `deepseek-v4-pro`**（agent-model 与 plan-model 同为 pro，或 agent=pro / plan=flash），用更强模型满足证据表契约；或先用契约 canary 对 flash/pro 做 A/B。
2. 保留 P0 门禁；不要为了通过而放宽「强 + 单一来源」规则。
3. 排查 Writer 重试/返修循环：41 条门禁日志对应的实际 writer 子任务数与 `maxContractRetries` / `maxRevisionRounds` 的关系，确认没有绕过守卫的重复派发。
4. 修复 `done(success=false)` 无 result 的收尾：确保失败文本能到达客户端。

## 产物

| 文件 | 说明 |
|---|---|
| `benchmark/verify_reviewer16k/app_deepseek_run.log` | 运行一应用日志 |
| `benchmark/verify_reviewer16k/capture_deepseek.jsonl` | 运行一 STOMP 消息 |
| `benchmark/verify_reviewer16k/app_deepseek_run2.log` | 运行二应用日志 |
| `benchmark/verify_reviewer16k/capture_deepseek_run2.jsonl` | 运行二 STOMP 消息（2843 行） |
| `src/test/java/com/xtfcg/orchestraresearch/agent/ReActMissingStatusTest.java` | 缺 current_state 兼容测试 |
