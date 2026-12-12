# ReAct 与报告完整性修复 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 修复 2026-11-25 任务 trace 暴露的四个确定性缺陷：报告章节名契约不一致、ReAct 多 key action 静默丢弃、历史压缩切断 action JSON、Analyst 输出上限过低导致截断。

**Architecture:** 四项改动互相独立，分别落在报告完整性检查、ReAct 执行循环、历史压缩、Analyst 生成参数四处；每项都用回归测试锁定行为，不改变现有正常路径。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · JUnit 5 · AssertJ · Mockito · Maven

## Global Constraints

- Java 17：禁止使用 `List.getLast()` 等 Java 21 API。
- 只跑受影响模块的定向测试（用户偏好），最终再跑一次合并回归命令；不要每次全量 `mvn test`。
- 不新增依赖；不修改 `application.yaml` 的 `xtfcg.ai.report.required-sections` 默认值。
- 保持现有语义：Writer/Reviewer 截断仍抛异常；Analyst 截断仍返回部分结果 + `[输出达到上限，分析未完成]`。
- 单 key action、无 action 的历史压缩行为必须与改动前一致。
- commit message 用中文短句；两个 ReAct 修复合并为一次提交。
- 不 stage 本次分析产生的 `benchmark/analyze_langfuse_run.py`、`benchmark/trace_analysis_*.md` 等未跟踪文件。

## 开工前基线

- [ ] **Step 0: 确认受影响测试当前为绿**

```bash
mvn -Dtest=ReportCompletenessCheckerTest,ReviewerNodeCompletenessTest,ReActHistoryBudgetTest,GenerationBaseAgentTruncationTest test
```

Expected: `BUILD SUCCESS`，现有测试全部通过。若基线不绿，先停下排查，不要开始改动。

---

## File Structure

**Modify**
- `src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportProperties.java` — 新增章节别名配置。
- `src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportCompletenessChecker.java` — 标题级别名匹配。
- `src/main/resources/prompts/writer/ReportWriterOutlineSystem.txt` — 强制大纲使用必需章节标题。
- `src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java` — 多 key action 展开 + 压缩边界保护。
- `src/main/java/com/xtfcg/orchestraresearch/agent/node/AnalystNode.java` — 输出上限 8192 → 16384。
- `README.md` — 记录章节别名行为。

**Test**
- `src/test/java/com/xtfcg/orchestraresearch/agent/review/ReportCompletenessCheckerTest.java` — 新增 2 个用例。
- `src/test/java/com/xtfcg/orchestraresearch/agent/ReActMultiActionTest.java` — 新建。
- `src/test/java/com/xtfcg/orchestraresearch/agent/ReActHistoryBudgetTest.java` — 新增 2 个用例。
- `src/test/java/com/xtfcg/orchestraresearch/agent/node/AnalystNodeMaxTokensTest.java` — 新建。

---

### Task 1: 报告章节契约（别名 + 大纲标题约束）

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportProperties.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportCompletenessChecker.java`
- Modify: `src/main/resources/prompts/writer/ReportWriterOutlineSystem.txt`
- Modify: `README.md`
- Test: `src/test/java/com/xtfcg/orchestraresearch/agent/review/ReportCompletenessCheckerTest.java`

**Interfaces:**
- Consumes: 现有 `ReportProperties.getRequiredSections()` 与 `ReportCompletenessChecker.check(String html)`。
- Produces: `ReportProperties.getSectionAliases()` 返回 `Map<String, List<String>>`；`ReportCompletenessChecker` 在标题中匹配别名。

- [ ] **Step 1: 写失败测试**

在 `ReportCompletenessCheckerTest` 末尾追加两个测试方法（保留现有 `allSections()` 等辅助方法）：

```java
    @Test
    void conclusionAliasHeadingSatisfiesRequiredSection() {
        var result = checker.check(html(
                "<h1>研究背景</h1><h2>结论</h2><h2>关键发现</h2>"
                        + "<h2>不足与风险</h2><h2>建议</h2><p>正文内容足够长。</p>"));

        assertThat(result.passed()).isTrue();
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void conclusionAliasInBodyTextOnlyDoesNotCount() {
        var result = checker.check(html(
                "<h1>研究背景</h1><p>本文结论如下。</p><h2>关键发现</h2>"
                        + "<h2>不足与风险</h2><h2>建议</h2><p>正文内容足够长。</p>"));

        assertThat(result.passed()).isFalse();
        assertThat(result.problems()).anyMatch(p -> p.contains("核心结论"));
    }
```

- [ ] **Step 2: 跑测试确认失败**

```bash
mvn -Dtest=ReportCompletenessCheckerTest test
```

Expected: `conclusionAliasHeadingSatisfiesRequiredSection` 失败（expected true but was false）；第二个用例此时通过，作为回归护栏。

- [ ] **Step 3: 实现别名配置**

`ReportProperties.java` 增加 import 与字段：

```java
import java.util.LinkedHashMap;
import java.util.Map;
```

```java
    /** 必需章节的标题别名：仅在标题文本中匹配，避免正文里出现“结论”就误判。 */
    private Map<String, List<String>> sectionAliases = new LinkedHashMap<>(Map.of(
            "核心结论", List.of("结论")));
```

- [ ] **Step 4: 实现标题级别名匹配**

`ReportCompletenessChecker.java` 增加 import：

```java
import java.util.regex.Pattern;
```

在类内新增常量：

```java
    private static final Pattern HEADING_PATTERN =
            Pattern.compile("<h[1-6][^>]*>(.*?)</h[1-6]>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
```

把 `check` 中的章节循环改为调用新方法：

```java
        for (String section : props.getRequiredSections()) {
            if (StrUtil.isNotBlank(section) && !containsSection(html, text, section)) {
                problems.add("缺少章节：" + section);
            }
        }
```

在 `check` 后新增私有方法：

```java
    /**
     * 精确章节名沿用可见文本匹配；别名只认标题，避免正文里的“结论”蒙混过关。
     */
    private boolean containsSection(String html, String text, String section) {
        if (text.contains(section)) {
            return true;
        }
        var aliases = props.getSectionAliases().getOrDefault(section, List.of());
        if (aliases.isEmpty()) {
            return false;
        }
        var matcher = HEADING_PATTERN.matcher(html);
        while (matcher.find()) {
            var heading = HtmlUtil.cleanHtmlTag(matcher.group(1)).trim();
            for (String alias : aliases) {
                if (StrUtil.isNotBlank(alias) && heading.contains(alias)) {
                    return true;
                }
            }
        }
        return false;
    }
```

- [ ] **Step 5: 跑测试确认通过**

```bash
mvn -Dtest=ReportCompletenessCheckerTest test
```

Expected: `BUILD SUCCESS`，两个新用例通过，原有用例不回归。

- [ ] **Step 6: 强化大纲提示词**

`src/main/resources/prompts/writer/ReportWriterOutlineSystem.txt` 第 3 条：

Old:

```text
3. sections 为 4~7 个，按逻辑顺序覆盖：研究背景、核心结论、关键发现、不足与风险、建议；可按内容需要拆分关键发现。
```

New:

```text
3. sections 为 4~7 个；必须原样包含以下 5 个标题（可在标题后追加副标题）：研究背景、核心结论、关键发现、不足与风险、建议；关键发现可拆成多个 section，但每个 heading 必须以“关键发现”开头。
```

- [ ] **Step 7: 更新 README**

在 `README.md` 的“已知约束”中，紧跟“截断与完整性”这一条之后新增：

```markdown
- **完整性检查的章节别名**：`xtfcg.ai.report.required-sections` 的 `核心结论` 允许用标题 `结论` 替代（别名只匹配标题，不匹配正文）；其余章节仍按可见文本匹配。
```

- [ ] **Step 8: Commit**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportProperties.java \
        src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportCompletenessChecker.java \
        src/main/resources/prompts/writer/ReportWriterOutlineSystem.txt \
        src/test/java/com/xtfcg/orchestraresearch/agent/review/ReportCompletenessCheckerTest.java \
        README.md
git commit -m "fix(report): 完整性检查支持结论别名"
```

---

### Task 2: ReAct 同一 action map 多工具全量执行

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java:552-586`
- Test: `src/test/java/com/xtfcg/orchestraresearch/agent/ReActMultiActionTest.java`（新建）

**Interfaces:**
- Consumes: `actionRegistry`（`Map<String, Function<Map<String,Object>, String>>`）、`ReActInput.getAction()` 返回 `List<Map<String,Object>>`。
- Produces: 无生产 API 变化；`agentOutput` 保持 private，测试用 `ReflectionTestUtils.invokeMethod` 调用。

- [ ] **Step 1: 写失败测试**

新建 `src/test/java/com/xtfcg/orchestraresearch/agent/ReActMultiActionTest.java`：

```java
package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.agent.bean.ReActInput;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 同一 action map 里模型偶尔会塞多个工具；
 * ReActBaseAgent 必须全部执行，不能只取第一个 key。
 */
class ReActMultiActionTest {

    static class TestAgent extends ReActBaseAgent {
        TestAgent() {
            super(mock(MessageSession.class));
        }

        void register(String name, Function<Map<String, Object>, String> fn) {
            actionRegistry.put(name, fn);
        }

        @Override
        protected String getCurrentStatus() {
            return "status";
        }

        @Override
        protected void addInitInput(List<Message> inputList, String task) {
        }
    }

    private static ReActInput input(Map<String, Object> action) {
        var status = new ReActInput.Status();
        status.setThinking("thinking");
        return ReActInput.builder().status(status).action(List.of(action)).build();
    }

    private static String run(TestAgent agent, ReActInput input) {
        var history = new LinkedList<Message>();
        history.add(new UserMessage("latest"));
        ReflectionTestUtils.invokeMethod(agent, "agentOutput", input, history,
                AssistantMessage.builder().content("").build());
        return history.get(history.size() - 1).getText();
    }

    @Test
    void executesAllKeysInSingleActionMap() {
        var agent = new TestAgent();
        var calls = new ArrayList<String>();
        agent.register("searchWeb", params -> {
            calls.add("web:" + params.get("query"));
            return "web-result";
        });
        agent.register("searchKnowledgeBase", params -> {
            calls.add("kb:" + params.get("query"));
            return "kb-result";
        });

        var action = new LinkedHashMap<String, Object>();
        action.put("searchWeb", Map.of("query", "web-q"));
        action.put("searchKnowledgeBase", Map.of("query", "kb-q"));

        var observation = run(agent, input(action));

        assertThat(calls).containsExactly("web:web-q", "kb:kb-q");
        assertThat(observation)
                .contains("searchWeb", "web-result")
                .contains("searchKnowledgeBase", "kb-result");
    }

    @Test
    void executesSingleKeyActionAsBefore() {
        var agent = new TestAgent();
        var calls = new ArrayList<String>();
        agent.register("searchWeb", params -> {
            calls.add("web:" + params.get("query"));
            return "web-result";
        });

        var action = new LinkedHashMap<String, Object>();
        action.put("searchWeb", Map.of("query", "web-q"));

        var observation = run(agent, input(action));

        assertThat(calls).containsExactly("web:web-q");
        assertThat(observation).contains("searchWeb", "web-result")
                .doesNotContain("searchKnowledgeBase");
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
mvn -Dtest=ReActMultiActionTest test
```

Expected: `executesAllKeysInSingleActionMap` 失败：`expecting ["web:web-q", "kb:kb-q"] but was ["web:web-q"]`；`executesSingleKeyActionAsBefore` 通过。

- [ ] **Step 3: 实现 action map 展开**

把 `ReActBaseAgent.agentOutput` 里 `// 1.run all action` 到 `NOTICE` 之前的代码替换为：

```java
        // 1. 展开 action map：模型可能把多个工具塞进同一个 map，
        //    只取第一个 key 会静默丢弃其余工具（如 searchKnowledgeBase）
        var flatActions = new ArrayList<Map<String, Object>>();
        for (var action : srcActionList) {
            if (action == null || action.isEmpty()) {
                continue;
            }
            if (action.size() > 1) {
                log.warn("同一 action map 包含多个工具，将全部执行: {}", action.keySet());
            }
            for (var entry : action.entrySet()) {
                var single = new LinkedHashMap<String, Object>();
                single.put(entry.getKey(), entry.getValue());
                flatActions.add(single);
            }
        }

        for (int i = 0; i < flatActions.size(); i++) {
            var action = flatActions.get(i);
            processActionList.add(action);
            try {
                var actName = action.keySet().stream().findFirst().orElseThrow();
                var actionResult = actionRegistry.get(actName).apply(BeanUtil.beanToMap(action.get(actName)));
                resultBuilder.append(action).append("->").append(actionResult).append("\n");
            } catch (Exception e) {
                log.error("error in running action:{}", action, e);
                resultBuilder.append(action).append("->").append("Exception:")
                        .append(StrUtil.truncateUtf8(e.getMessage(), 32)).append('\n');
                break;
            }
            if (i != flatActions.size() - 1 && this.isStatusSignificantChanged()) {
                break;
            }
        }
```

同时把紧随其后的 NOTICE 判断从 `srcActionList` 改为 `flatActions`：

```java
        if (processActionList.size() < flatActions.size()) {
            // 如果已经执行的动作数量小于总动作数量，则说明状态发生了显著变化，需要忽略已经执行的动作。
            // 注意：前面的操作会导致上下文发生重大变化，忽略以下操作：
            resultBuilder.append("NOTICE:previous action leads a significant change on context,ignore following action:");
            var ignore = new ArrayList<>(flatActions);
            ignore.removeAll(processActionList);
            ignore.forEach(act -> {
                resultBuilder.append(act);
                resultBuilder.append("\n");
            });
            // 您应该根据最新状态继续操作
            resultBuilder.append("You should continue you step based on the newest status");
        }
```

- [ ] **Step 4: 跑测试确认通过**

```bash
mvn -Dtest=ReActMultiActionTest test
```

Expected: `BUILD SUCCESS`，两个用例通过。

- [ ] **Step 5: 不提交（与 Task 3 合并提交）**

Task 2 与 Task 3 同属 ReAct 修复，完成 Task 3 后统一提交。

---

### Task 3: 历史压缩不切断 action JSON

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java:369-388`
- Test: `src/test/java/com/xtfcg/orchestraresearch/agent/ReActHistoryBudgetTest.java`

**Interfaces:**
- Consumes: `COMPACTED_OBSERVATION_KEEP_CHARS`（当前 200）与 `COMPACTED_OBSERVATION_MARKER`。
- Produces: `ReActBaseAgent.compactObservation(String text)`（package-private static）返回压缩后的文本；`ensureHistoryBudget` 调用它。

- [ ] **Step 1: 写失败测试**

在 `ReActHistoryBudgetTest` 末尾追加：

```java
    @Test
    void compressionKeepsTruncatedActionJsonIntact() {
        var text = "思路'" + "长思考".repeat(50) + "'的行动结果如下:\n"
                + "{searchWeb={\"query\":\"2024届 计算机专业 就业率 不足50% 辟谣 统计口径\"}}->\""
                + "搜索结果".repeat(100) + "\"";
        // 构造成“截断点落在 query 中间”的场景
        assertThat(text.indexOf("\n{")).isLessThan(200);
        assertThat(text.indexOf("->\"")).isGreaterThan(200);

        var compacted = ReActBaseAgent.compactObservation(text);

        assertThat(compacted).contains("2024届 计算机专业 就业率 不足50% 辟谣 统计口径");
        assertThat(compacted).contains("[历史观察已压缩");
        assertThat(compacted).doesNotContain("搜索结果");
    }

    @Test
    void compressionTruncatesObservationAfterAction() {
        var text = "思路'第1步'的行动结果如下:\n{searchWeb={\"query\":\"q\"}}->\"" + "x".repeat(500);

        var compacted = ReActBaseAgent.compactObservation(text);

        assertThat(compacted).contains("{searchWeb={\"query\":\"q\"}}");
        assertThat(compacted).contains("[历史观察已压缩");
        assertThat(compacted.length()).isLessThan(text.length());
    }
```

- [ ] **Step 2: 跑测试确认失败**

```bash
mvn -Dtest=ReActHistoryBudgetTest test
```

Expected: `COMPILATION ERROR` — `cannot find symbol: method compactObservation(String)`。

- [ ] **Step 3: 实现压缩边界保护**

在 `ReActBaseAgent` 的 `ensureHistoryBudget` 之后新增：

```java
    /**
     * 压缩旧观察：优先保留 action 参数，截断 observation 正文。
     * 直接从固定字符位置截断可能切断 action JSON（例如 query 字符串中间），
     * 这里把截断点移到 action 的 ->" 之后，保证历史中的 action 仍可解析。
     */
    static String compactObservation(String text) {
        if (StrUtil.isBlank(text) || text.length() <= COMPACTED_OBSERVATION_KEEP_CHARS) {
            return text;
        }
        int cut = COMPACTED_OBSERVATION_KEEP_CHARS;
        int firstAction = text.indexOf("\n{");
        if (firstAction >= 0 && cut < firstAction) {
            cut = firstAction;
        }
        int lastAction = text.lastIndexOf("\n{", cut);
        if (lastAction >= 0) {
            int separator = text.indexOf("->\"", lastAction);
            if (separator >= 0 && separator + 3 > cut) {
                cut = separator + 3;
            }
        }
        if (cut >= text.length()) {
            return text;
        }
        return text.substring(0, cut)
                + "\n" + COMPACTED_OBSERVATION_MARKER + "：原 " + text.length() + " 字符]";
    }
```

把 `ensureHistoryBudget` 中的压缩赋值改为：

```java
            var text = StrUtil.nullToEmpty(inputList.get(index).getText());
            inputList.set(index, new UserMessage(compactObservation(text)));
```

- [ ] **Step 4: 跑测试确认通过**

```bash
mvn -Dtest=ReActHistoryBudgetTest test
```

Expected: `BUILD SUCCESS`，新增 2 个用例与原有 3 个用例全部通过。

- [ ] **Step 5: Commit（包含 Task 2）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/ReActMultiActionTest.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/ReActHistoryBudgetTest.java
git commit -m "fix(react): 多工具 action 全量执行并保护压缩边界"
```

---

### Task 4: Analyst 输出上限放宽到 16384

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/node/AnalystNode.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/agent/node/AnalystNodeMaxTokensTest.java`（新建）

**Interfaces:**
- Consumes: `GenerationBaseAgent.maxTokens()` 默认 8192；`WriterNode` 已覆盖为 16384。
- Produces: `AnalystNode.maxTokens()` 返回 16384。

- [ ] **Step 1: 写失败测试**

新建 `src/test/java/com/xtfcg/orchestraresearch/agent/node/AnalystNodeMaxTokensTest.java`：

```java
package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 分析输出含结论/证据表/矩阵/建议，8k 上限实测会被截断；
 * 与 Writer 对齐到 16384。
 */
class AnalystNodeMaxTokensTest {

    @Test
    void maxTokensIsWideEnoughForAnalysis() {
        var analyst = new AnalystNode(mock(MessageSession.class));

        assertThat(analyst.maxTokens()).isEqualTo(16384);
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
mvn -Dtest=AnalystNodeMaxTokensTest test
```

Expected: `expected 16384 but was 8192`。

- [ ] **Step 3: 覆盖 maxTokens**

在 `AnalystNode` 的 `onTruncated` 方法之前新增：

```java
    /**
     * 分析输出包含结论、证据表、矩阵与建议，8k 上限实测会被截断；
     * 与 Writer 一致放宽到 16k（max_tokens 是上限，不生成就不计费）。
     */
    @Override
    protected int maxTokens() {
        return 16384;
    }
```

- [ ] **Step 4: 跑测试确认通过**

```bash
mvn -Dtest=AnalystNodeMaxTokensTest,GenerationBaseAgentTruncationTest test
```

Expected: `BUILD SUCCESS`；Analyst 截断仍返回部分结果 + `分析未完成` 标记。

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/agent/node/AnalystNode.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/node/AnalystNodeMaxTokensTest.java
git commit -m "fix(analyst): 输出上限放宽到 16384"
```

---

## 验收标准

### Task 1
- 带 `<h2>结论</h2>` 标题的报告通过完整性检查；`结论` 只出现在正文、没有标题时不通过。
- 精确标题（`核心结论`、`关键发现`、`不足与风险`、`建议`、`研究背景`）行为不变。
- 大纲提示词要求原样保留 5 个必需标题。

### Task 2
- `{searchWeb=..., searchKnowledgeBase=...}` 同 map 的两个工具都执行，调用顺序与 key 顺序一致。
- 历史 observation 同时包含两个工具的结果。
- 单 key action 行为与改动前一致。
- `isStatusSignificantChanged=true` 时，后续 action 仍进入 NOTICE。

### Task 3
- 截断点落在 action JSON 中间时，压缩后仍保留完整 action 参数（query 不残缺）。
- 截断点落在 observation 时，action 完整、observation 被截断。
- 原有“超预算压缩到预算内、保留最近 N 步”的测试不回归。

### Task 4
- `AnalystNode.maxTokens()` 返回 16384。
- Analyst `finish_reason=length` 时仍返回部分结果并追加 `[输出达到上限，分析未完成]`。
- Writer/Reviewer 的截断行为不变。

### 合并回归

```bash
mvn -Dtest=ReportCompletenessCheckerTest,ReviewerNodeCompletenessTest,ReActMultiActionTest,ReActHistoryBudgetTest,AnalystNodeMaxTokensTest,GenerationBaseAgentTruncationTest test
```

Expected: `BUILD SUCCESS`，全部通过。

### 可选人工验收（消耗真实 LLM 调用）

1. 启动应用，跑一个小型报告任务。
2. 用 `benchmark/analyze_langfuse_run.py --session <会话ID> --report-dir D:/tmp/my-manus --out ...` 分析。
3. 确认：
   - Researcher 的 `searchKnowledgeBase` 结果出现在 observation 中（脚本的“KB 未回传结果”为 0 或命中数 > 0）。
   - 最终报告含 `## 结论` 时不再因“缺少核心结论”被判 0 分。
   - Analyst 的 `gen_ai.request.max_tokens=16384`，无 `LENGTH`。

---

## 风险与回滚

- **Task 1**：别名只匹配标题，若 Writer 用 `<strong>结论</strong>` 而非标题会不通过。缓解：大纲提示词已强制标题；LLM 复审仍是内容兜底。回滚：删除 `sectionAliases` 与 `containsSection` 的别名分支。
- **Task 2**：多 key map 展开后历史变成“一行一个 action”，与 schema 一致；若某 agent 依赖原 map 分组（当前无），需回滚展开逻辑。回滚：恢复 `srcActionList` 单 key 循环。
- **Task 3**：压缩后可能保留更多字符，循环会继续压缩后续观察；仍超预算时沿用现有 WARN 日志。回滚：恢复 `StrUtil.subPre` 行。
- **Task 4**：16k 只是上限，不生成不计费；若供应商拒绝更大 max_tokens，回退到 8192。回滚：删除 `AnalystNode.maxTokens()` 覆盖。

---

## Out of Scope（本次不做的 P2）

- 检索词卫生：≤8 词硬约束、`site:` 权威源、补运维/SRE 与中高级岗位、人社部查询。
- KB 检索相关性与结果合并展示（多 key 修复后结果会回传，但相关性另议）。
- 最终报告结尾孤立 `</h2>` 的严格 HTML 嵌套校验。
- Langfuse 额外埋点（agent/finish_reason 显式元数据）。
- 自动重跑完整研究任务作为 CI 用例。
- 提交分析脚本与本次 trace 报告。

---

## 执行记录（2026-11-26）

- 已提交：`06fc661`、`a7de9f5`、`ee25eb1`、`9788306`、`874b7f9`；定向回归 22 个用例全绿。
- 真实验证（`verify-fixes-2026-11-25-r1`）：Analyst 11,673 tokens 无截断；报告含 `## 核心结论`、确定性检查通过；5 次压缩、`压缩残片: 0`；KB 多 key 路径未触发（5 条独立 KB 查询均执行）。
- 新发现并已修：Reviewer-Judge 在备用 deepseek 上 8192 截断（主候选 kimi 3×180s 超时）；`874b7f9` 放宽到 16384，仅单测，待真实复跑。
- 剩余：plan-model 180s 超时 / Judge 输入过大；下次先停/重启应用加载新代码再验证 Reviewer 16k。验证报告见 `benchmark/verification_2026-11-26.md`，记忆见 `task-trace-fixes-2026-11`。
