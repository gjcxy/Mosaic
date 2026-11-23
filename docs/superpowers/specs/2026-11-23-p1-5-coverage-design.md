# P1-5 覆盖度跟踪代码化设计

> 日期：2026-11-23
> 状态：已确认，待实现
> 前置：`docs/superpowers/RECALL_ISSUE.md` 问题 3 / P1-5；P1-4 已完成

## 1. 背景与目标

问题 3 的证据显示：Researcher 在 thinking 中能说出缺口，但实际发起的网络搜索大量重复；覆盖度跟踪只停留在提示词引导，没有代码层强制去重。

本设计在 `ResearcherNode` 的 ReAct 循环中维护结构化的「已覆盖网络搜索方向」，派发 `searchWeb` 前做重复检测；重复 query 不调用真实搜索，直接向模型返回拒绝提示并引导换方向。

**验收目标**
- 完全重复、词序调整、空格/写法差异的 query 被拒绝；不同方向的 query 放行。
- 被拒绝的 action 不产生 Tavily 调用。
- 模型每轮能看到已覆盖方向；连续被拒时能收敛到 `done`，不会死循环。

## 2. 非目标

- 不拦截 `searchKnowledgeBase`（保持原行为，避免误伤交叉验证/不同 topK 的合理重查）。
- 不修改 `SearchTool`（单例）与 `ReActBaseAgent` 通用动作派发逻辑。
- 不做语义向量相似度或 LLM 判定；不引入同义词词典。
- 不加配置开关（先固定阈值 0.8，需要灰度再补）。
- 不做真实 LLM 端到端验收（实现后另行决定）。

## 3. 架构与组件

### 3.1 SearchCoverageGuard（新增，`tool` 包）

纯 Java、无 Spring 依赖，每个 `ResearcherNode` 实例持有一个：

```java
public final class SearchCoverageGuard {
    public static final double DEFAULT_THRESHOLD = 0.8;

    public Optional<Rejection> check(String rawQuery);
    public List<String> coveredQueries();
    public int consecutiveRejections();

    public record Rejection(String query, String matchedQuery, double similarity) {}
}
```

- `check` 是唯一写入口：放行时记录该 query 的生效方向；拒绝时不记录、连续拒绝计数 +1。
- 放行任意 query 时连续拒绝计数清零。
- 已覆盖方向按接受顺序保存，`coveredQueries()` 返回不可变视图。

### 3.2 ResearcherNode

- `initActionMap()`：先 `actionRegistry.clear()` 再 `super.initActionMap()`，随后包装 `searchWeb`：
  1. 取 `query` 参数；
  2. `guard.check(query)`；
  3. 拒绝：返回拒绝文案，记录 `🚫 重复搜索已拦截` 日志，不调用原动作；
  4. 放行：调用原动作。
- `getCurrentStatus()`：在原状态文本后追加「已覆盖的网络搜索方向」（最多 20 条；为空显示“暂无”）。
- 守卫检查抛异常时 fail-open：WARN 并放行，绝不阻断采集。

### 3.3 提示词（BrowserCollectorSystem.txt）

在「采集策略」增加：

- 搜索前先检查【已覆盖的网络搜索方向】；覆盖度 ≥80% 的重复 query 会被系统拒绝。
- 收到拒绝提示后必须更换数据口径、对象、时间范围或来源，不要换词重搜同一维度。
- 连续被拒且已无新方向时，直接 `done` 汇总已有数据并说明缺口。

## 4. 相似度判定

1. 用 `SearchQueryRules.effectiveQueries(rawQuery)` 得到生效 query（已剥离媒体名、超长拆分）。
2. 对每条生效 query 提取两类特征：
   - 关键词集合：小写、标点转空格、按空白切分；
   - 字符二元组集合：去空格后的相邻两字符。
3. 相似度 = `max(关键词集合 Jaccard, 字符二元组 Jaccard)`。
4. 与任一历史生效 query 相似度 `>= 0.8` 即判重复；命中多条时取最高分与对应原始 query。
5. 一条原始 query 拆成多条生效 query 时，任一条重复即拒绝整条 action。

选择理由：
- 关键词 Jaccard 处理词序调整（集合无序）；
- 字符二元组处理「AI芯片 ↔ AI 芯片」「全球AI融资 ↔ 全球 AI 融资」等空格/写法差异；
- 取最大值避免单一指标漏判，阈值仍与验收标准一致。

## 5. 数据流

```
模型输出 action(searchWeb)
  → ResearcherNode 包装层提取 query
  → SearchCoverageGuard.check
      ├─ 重复：返回拒绝文案（含命中 query、相似度、换方向提示）
      └─ 放行：记录方向 → 调用 SearchTool.searchWeb
  → 动作结果进入 ReAct 观察
  → 下一轮 getCurrentStatus 展示已覆盖方向
```

## 6. 错误处理

| 情况 | 行为 |
|---|---|
| query 为空 / 无有效特征 | 放行，交给 SearchTool 返回“未搜索到”类提示 |
| 守卫内部异常 | fail-open 放行 + WARN |
| 连续拒绝 ≥3 次 | 拒绝文案追加「若无新方向请直接 done」 |
| 步数耗尽 | 沿用 ReActBaseAgent 的 maxStep 收尾，结构上不会死循环 |

## 7. 测试

**SearchCoverageGuardTest**
- 完全重复被拒（相似度 1.0）；
- 词序调整被拒；
- 空格/写法差异被拒；
- 媒体名差异被拒（复用 effectiveQueries）；
- 长 query 拆分后局部重复被拒；
- 不同方向放行；
- 空白 query 放行且不记录；
- 连续拒绝达到阈值后 `consecutiveRejections` 正确。

**ResearcherCoverageGuardTest**
- 重复 action 不调用真实 `searchWeb`；
- 不同 query 正常调用；
- 状态栏包含已覆盖方向；
- 守卫异常时 fail-open 放行。

## 8. 验收标准

| # | 标准 | 判定方式 |
|---|---|---|
| 1 | `coveredDimensions` 结构化维护，派发前检测并拒绝重复 query，提示换方向 | 单测：完全重复拒绝、换说法识别、不同 query 放行 |
| 2 | 重跑同一研究任务，重复 query 占比相对 P0-0 基线 ≤20% | 新 trace 统计（实现后决定是否执行） |
| 3 | 覆盖度不下降：报告仍覆盖 Planner 规划的全部维度 | 人工核对（实现后决定是否执行） |
| 4 | 无死循环：全部候选被拒时能在剩余步数内收敛并 `done` | 连续拒绝提示单测 + maxStep 结构性保证 |
