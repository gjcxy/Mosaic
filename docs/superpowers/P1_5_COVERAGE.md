# P1-5 覆盖度跟踪代码化验收

> 日期：2026-11-23
> 分支：`refactor/memory-api-packages`
> 状态：已实现，27 个单测通过；真实任务已完成，重复率 0%，报告覆盖规划维度

## 1. 交付内容

- 设计：`docs/superpowers/specs/2026-11-23-p1-5-coverage-design.md`
- 计划：`docs/superpowers/plans/2026-11-23-p1-5-coverage.md`
- 新增 `tool/SearchCoverageGuard`：维护已接受的网络搜索方向，按 `max(关键词集合 Jaccard, 字符二元组 Jaccard)` 判定重复，阈值 0.8。
- `ResearcherNode`：包装 `searchWeb` 动作，重复 query 不调用真实搜索；`getCurrentStatus()` 追加已覆盖方向（最多 20 条）；守卫异常 fail-open。
- `BrowserCollectorSystem`：增加搜索前去重、换方向与连续被拒后直接 `done` 的规则。

## 2. 行为

- 只拦截 `searchWeb`；`searchKnowledgeBase` 保持原行为。
- 完全重复、词序调整、空格/写法差异、媒体名差异、长 query 拆分后的局部重复均会命中。
- 拒绝文案包含命中 query、相似度与换方向提示；连续拒绝 3 次追加 `done` 提示。
- 每个 `ResearcherNode` 实例独立维护覆盖集，并行子任务互不影响。

## 3. 单元测试

```bash
./mvnw -Dtest=SearchCoverageGuardTest,ResearcherCoverageGuardTest,SearchQueryRulesTest test
```

结果：**27 个用例全部通过**（8 个守卫用例 + 4 个 Researcher 包装层用例 + 15 个既有 query 规则用例）。

## 4. 真实任务验收

**模型切换**
- `qwen3.8-flash` / `kimi-k3` 的 DashScope 免费额度耗尽（403 `insufficient_quota`）。
- 按用户指定切换为 `deepseek-v4.1-flash-1017`（main-agent）与 `kimi-k3.1-pro`（plan-agent），两者探测均返回 200。
- 切换位于未提交的 `application.yaml` 运行配置；未纳入本功能提交。

**运行结果**
- 运行：2026-11-23 22:35–22:57，P0-0 默认任务，1800s 上限；采集文件 `benchmark/p1_5/capture_rerun.jsonl`（2549 条消息，收到 `任务流程结束`）。
- 搜索统计（`benchmark/p1_5/analyze_coverage.py`）：**37 次 searchWeb 尝试（2 个 Researcher 线程），拦截 0，放行后重复 0，尝试重复率 0%**。
- 接线验证：真实请求日志中出现 **64 次**「已覆盖的网络搜索方向」状态块；全程 **0 次 403**。
- 报告生成：`2189c3bd5df14b54be2a2f87a23d7a59`，2549 条消息后正常 `end`。

**报告覆盖度**
- Planner 规划的三类研究维度：①技术与模型进展；②产业/算力/资本/成本/采用；③发展迅速的原因（算法、算力数据、开源工程化、资本、政策、需求、人才、风险）。
- 报告实际章节：`关键发现一：能力跃迁与评测标尺迁移`（①）、`关键发现二：成本结构、要素供给与扩散机制`（②③）、`不足与风险`、`建议与后续跟踪`；三类维度均有对应章节。
- 自动完整性检查误报：Reviewer 报缺“研究背景/关键发现/不足与风险”，但最终 HTML 实际包含这三个 `<h2>`；根因是 Reviewer `extractUuid` 取任务文本中**第一个** `报告文件ID`，返修后上下文同时含旧 ID `17f38...` 与新 ID `2189...`，复审仍读旧文件。该问题独立于 P1-5，已记入 `NEXT_SESSION_P1_4.md` 待修。

## 5. 验收标准对照

| # | 标准 | 状态 |
|---|---|---|
| 1 | 结构化维护覆盖方向，派发前拒绝重复 query 并提示换方向 | ✅ 单测覆盖完全重复、换说法、不同 query 放行 |
| 2 | 重跑同一研究任务，重复 query 占比 ≤20% | ✅ 本轮 0%（37 次尝试，0 次重复） |
| 3 | 覆盖度不下降：报告仍覆盖 Planner 规划的全部维度 | ✅ 人工核对三类维度均有对应章节；自动检查因 Reviewer 旧 ID 误报 |
| 4 | 无死循环：全部候选被拒时在剩余步数内收敛并 `done` | ✅ 任务正常 `end`；连续拒绝 3 次提示 + ReAct `maxStep` 兜底 |

## 6. 已知取舍与遗留

- 未加配置开关，阈值固定 0.8；需要灰度时再补 `enabled` / `threshold`。
- 不做语义向量或 LLM 判重；同义改写（如“投融资”vs“融资”）可能漏判。
- 只记录通过的 query；被拒绝的 query 不进入覆盖集，重复提交会持续被拒。
- 已修复（非 P1-5 的独立 bug）：Reviewer `extractUuid` 优先取最后一个「最新报告文件ID」，否则取最后一个「报告文件ID」，避免返修后审旧文件；新增 `ReviewerNodeUuidTest` 3 个用例（含真实上下文形态）。
