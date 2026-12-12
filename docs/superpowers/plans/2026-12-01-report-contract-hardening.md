# 报告契约硬化与返修遵从性修复计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 止住“每次真实运行都暴露一个新问题”的循环：把报告关键不变量从提示词软约束下沉为确定性门禁，建立单一契约源与结构化返修，让不合规报告在落盘前失败，让提示词/模型改动可在几分钟内验证。

**Architecture:** 四阶段递进。P0 在 Writer 落盘前增加契约门禁（必需章节、证据强度表、返修不得回退项、来源/表格基础校验）；P1 把契约收敛为 `ReportContract` 单一事实源并注入所有提示词，返修改为结构化条目；P2 建立快速契约 canary 与运行记分卡；P3 处理模型切换与 Writer 模型选择。P0 是本计划的可执行部分，P1-P3 给出设计、任务边界与验收标准，实施前各自拆出详细计划。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Hutool · JUnit 5 · AssertJ · Mockito · Maven · Python 3（canary 脚本）

**依据：** 2026-11-25 ~ 2026-12-01 真实运行与修复记录（`benchmark/verify_reviewer16k/verification_*.md`）、`docs/superpowers/specs/2026-11-29-reviewer-judge-streaming-design.md`。

## Global Constraints

- Java 17：禁止使用 `List.getLast()` 等 Java 21 API。
- 不新增依赖；不改 `application.yaml` 的既有配置结构。
- 只跑受影响模块的定向测试，不跑全量 `mvn test`。
- 保持现有语义：Writer/Reviewer 截断仍失败；Analyst 截断仍返回部分结果；Reviewer 判定 `finish_reason=length` 仍抛 `LlmOutputTruncatedException`。
- 不 stage `src/main/resources/application.yaml` 的既有本地修改，也不 stage `benchmark/` 未跟踪产物。
- commit message 用中文短句；同类改动合并提交。
- 门禁失败必须不落盘、任务标记失败，并在结果文本中列出逐条违规项。

---

## 1. 问题与证据

### 问题 A：Writer 末版返修回退硬约束（直接导致 12-01 任务 45 分失败）

**证据：**

| 版本 | 证据强度列 | 单一来源标注 |
|---|---|---|
| `df58727e`（第 1 轮返修） | 有 | 全部「弱」、交叉验证「中」 |
| `8c10e5e`（最终稿） | **被删除** | 「大模型岗位翻倍」「阿里 AI 岗超 60%」仍标「强」 |

Planner 最终返修子任务已明确写「已达标项（证据强度列与降级…）不得回退」，Writer 仍删列并保留错误标注；Judge 终审 45 分。

**影响：** 不合规报告被保存并作为最终交付；任务在最后一轮返修后失败，没有恢复空间。

### 问题 B：超长返修指令下 Writer 遵从性衰减

**证据：** 12-01 最终返修子任务包含 6 大类、数十条要求（核心结论重写、建议章重写、链接补齐、重复章节合并、表格渲染、归因删除），Writer 丢失了其中“不得回退证据强度列”这一条。

**影响：** 每轮返修都可能修好一部分、回退另一部分；Reviewer 只能事后发现。

### 问题 C：报告契约散落多处，存在漂移

**证据：** 必需章节同时存在于 `ReportProperties.requiredSections`、`ReportWriterOutlineSystem.txt`、Planner 提示词、Reviewer 提示词；证据分级规则在 Writer 章节/大纲、Planner、Reviewer 四处重复。12-01 之前 Judge 甚至建议把 5 章结构整体替换，与硬契约冲突。

**影响：** 改一处无法保证全链路生效；不同阶段的“必需项”定义不一致。

### 问题 D：校验太晚，返修轮次有限

**证据：** 12-01 的证据表回退在最终 Judge 才被发现，此时返修上限 2 轮已用尽；11-30 的缺「研究背景」也是整篇生成后才被确定性检查判失败。

**影响：** 晚期发现 = 任务失败；没有机会在 Writer 落盘前拦截。

### 问题 E：没有快速契约 canary，反馈周期是整跑

**证据：** 每次修复后只能跑一次 7~30 分钟真实任务验证，一次通常只暴露一个失败模式（11-29→11-30→12-01 连续三次新问题）。当前只有代码单测，没有 LLM 输出契约的定向验证。

**影响：** 修复速度受整跑周期限制；回归不可快速发现。

### 问题 F：提示词规则冲突、没有优先级

**证据：** Judge 曾要求把 5 章改成 6 章（与必需章节契约冲突）；整体重写 vs 不得回退；证据分级 vs 审核建议删表。提示词不断累积规则，但没有“硬契约 > 审核建议 > Planner 任务 > 风格”的优先级。

**影响：** 模型在不同轮次选择不同权威，行为不可预测。

### 问题 G：模型/供应商切换带来行为漂移

**证据：** kimi 额度耗尽后快速降级 deepseek；main-agent 从 deepseek 切到 qwen-flash 后 Writer 单章长度骤降；plan-model 切 qwen4-max 后流式/输出行为变化。每次切换都可能改变契约遵从性。

**影响：** 同一套提示词在不同模型上表现不同；切换前没有验证清单。

---

## 2. 根因

1. **关键不变量依赖提示词软约束**：必需章节、证据分级、来源链接、表格格式、返修“不得回退”都没有确定性门禁。
2. **契约没有单一事实源**：多处硬编码副本，配置与提示词各自漂移。
3. **校验点太晚**：Writer 落盘前不校验，问题留到 Reviewer/Judge，返修轮次耗尽即失败。
4. **返修是长自然语言**：没有结构化条目，模型在长指令中丢项；没有机械校验。
5. **提示词修复是概率性的**：加规则提高平均合规率，但不能保证不变量；规则累积还会冲突。
6. **验证回路太长**：没有针对每条契约的快速 canary，只能靠整跑发现一个个新问题。
7. **缺少优先级与责任边界**：Judge、Planner、Writer 都可以改写要求，但没有“谁不能覆盖什么”的硬规则。

---

## 3. 修复策略总览

| 阶段 | 解决的问题 | 核心交付物 | 优先级 | 依赖 |
|---|---|---|---|---|
| **P0** | A、D | Writer 落盘前契约门禁（证据表 + 返修不得回退 + 必需章节 + 基础来源/表格校验） | 最高 | 现有 `ReportProperties` / `ReportCompletenessChecker` |
| **P1** | B、C、F | `ReportContract` 单一契约源 + 提示词注入 + 结构化返修清单 | 高 | P0 的门禁接口 |
| **P2** | E | 契约 canary 套件 + 运行记分卡 + 模型切换清单 | 中 | P1 的契约对象 |
| **P3** | G | Writer 模型评估、失败可解释、返修策略优化 | 按需 | P1/P2 |

**原则：**
- 能在 Writer 落盘前确定性判定的，不留给 Reviewer/Judge。
- 硬契约 > 审核建议 > Planner 任务 > 风格优化。
- 每新增一条契约，必须同时有：代码门禁或固定 canary + 验收 fixture。

### 3.1 影响范围（改哪里、可能连累谁）

| 变更 | 直接影响（类/模块） | 间接影响 | 影响级别 | 防护/验证 |
|---|---|---|---|---|
| P0 Writer 落盘前门禁 | `WriterNode`（单次与分章节两条保存路径）、`FileStorageService`（只新增读取上一稿）、`ReportCompletenessChecker`（多一次调用）、`EvidenceTableValidator`、`ReportContractViolationException` | `PlannerNode`（Writer 失败子任务可能增多）、`ReviewerNode`（少收到不合规稿）、任务耗时（多一次文件读）与终态 | 中 | `WriterNodeContractGateTest` + 既有 Writer 回归 |
| P0 证据表校验 | 仅 `WriterNode` 调用；校验器无状态 | 误杀合规报告会表现为 Writer 失败 → Planner 返修/收尾 | 中 | 5 个校验器用例 + 合规/不合规 fixture |
| P0 契约异常 | `BaseAgent.solveTask` 的通用异常路径（已存在，不改代码） | 任务 `isFailed=true`，结果文本变化 | 低 | 门禁用例断言结果文本 |
| P1 `ReportContract` 单一契约源 | `ReportProperties`、`ReportCompletenessChecker`、`WriterNode`、`PromptManagement` | `PromptManagement` 被所有 Agent 共用（Planner/Researcher/Analyst/Writer/Reviewer）——注入逻辑若有误，可能影响所有提示词 | **高** | 渲染单测 + P2 canary；Confined 到占位符替换 |
| P1 结构化返修 | `ReviewerNode` 输出 schema、`PlannerNode`/`ResearchPlannerSystem.txt`、`WriterNode` 任务解析 | 返修流程、重试策略、旧提示词兼容 | **高** | 结构化 schema 单测 + 真实返修 canary |
| P2 契约 canary / 记分卡 | `benchmark/contract_canary/`、`analyze_langfuse_run.py` | 无生产影响 | 低 | 脚本自测 |
| P3 Writer 模型切换 | `application.yaml`（Writer/main-agent 模型） | 报告质量、token 成本、长返修遵从率 | 中 | 模型切换清单 + canary + 成本对比 |

**明确不受影响的模块（P0）：**
- `ResearcherNode`、`AnalystNode`、`ReActBaseAgent` 核心循环：不改代码；Writer 失败通过既有 `isFailed` 路径传递。
- RAG / pgvector / ES / 记忆模块：不涉及。
- WebSocket / 前端协议：不新增消息类型；Writer 失败走既有失败结果路径。
- `AgentFactory`：WriterNode 构造器不变，新增字段由 Spring `@Resource` 注入。

**P1 需要额外保护的点：**
- `PromptManagement` 是共享服务，注入 `{{REPORT_CONTRACT}}` 时必须保证未包含占位符的提示词原样返回，并有 Researcher/Analyst 提示词的回归断言。
- 结构化返修 schema 变更要兼容旧 Planner/Reviewer 输出（缺 `revision_items` 时按旧逻辑处理）。

### 3.2 技术债务登记（临时方案 / 何时重构 / 为什么现在不做）

| ID | 债务项 / 临时方案 | 位置 | 为什么现在不能彻底解决 | 重构时点 / 触发条件 |
|---|---|---|---|---|
| TD-1 | 证据表靠表头关键词、来源分割和「否/部分/间接」字符串判断 | `EvidenceTableValidator` | 彻底方案需要 Writer 输出**结构化证据清单**（数据项、来源 ID、是否独立、核验状态），涉及输出契约、报告模板与来源库；当前先用启发式挡住已发生的回退 | P1/P2 之后；出现误杀/漏判或证据表成为固定交付物时 |
| TD-2 | 返修「不得回退」靠任务文本关键词（证据强度 / 不得回退）检测 | `WriterNode.validateReportContract` | 需要 Planner/Reviewer 输出结构化 `revision_items`（类型化 must_keep），当前改 schema 会影响返修协议 | **部分实现 `3f196e8`**：结构化项主路径已落地（`RevisionItems` + Planner 追加 + 门禁 must_keep），字符串启发式保留为兜底；真实复跑待做 |
| TD-3 | 契约文本在 4 个提示词中重复 | `ReportWriterOutlineSystem.txt`、`ReportWriterSectionSystem.txt`、`ResearchPlannerSystem.txt`、`QualityReviewerPrompt.txt` | 彻底方案需要 `ReportContract` + `PromptManagement` 注入，改动共享服务，需先有 canary 保护 | **已实现 `dbcd319`**（2026-12-02）；P2 canary 待做 |
| TD-4 | Writer 与 Reviewer 各跑一次完整性检查 | `WriterNode` + `ReviewerNode` | 重复计算很便宜；抽取共享 validator 属于跨模块重构，当前优先保证门禁落地 | P1 契约对象落地时顺便收敛 |
| TD-5 | 证据/来源门禁不受 `xtfcg.ai.report.enabled` 控制 | `WriterNode.validateReportContract` | 需要明确「总开关是否关闭所有契约」的产品语义；当前选择安全优先（即使完整性检查关闭也拦证据回退） | P1 与配置语义一起定 |
| TD-6 | 只检查新稿是否有证据强度列，不做上一稿逐行对比 | `WriterNode.readPreviousReport` + `EvidenceTableValidator` | 逐行对比需要结构化证据清单与稳定数据项 key，启发式对比会误判 | **挂起**：等待 TD-1 结构化证据清单；不用启发式强行实现，避免误杀 |
| TD-7 | 只认 HTML `<table>`，不处理 Markdown 表格/渲染格式 | `EvidenceTableValidator` | 彻底方案需要统一报告输出格式（HTML vs Markdown）与渲染校验 | P2；出现格式类失败时 |
| TD-8 | 来源链接只做「已补全 + 无 URL」启发式 | `WriterNode.validateReportContract` | 完整校验需要 URL 可访问性/域名白名单，涉及网络与成本 | P2/P3 |
| TD-9 | P0 真实任务验收未做，fixture 都是单测 | 测试 | 真实任务成本 7~30 分钟，且失败场景不一定复现；先以单测锁定 12-01 fixture | **已完成**：2026-12-02 P0 真实验收（qwen4-max）门禁两次拦截违规稿且未落盘、第三次通过；后续 DeepSeek 运行进一步验证 |
| TD-10 | Writer 测试未注入 validator 时门禁跳过 | `WriterSectionedTest` 等 | 保持旧测试轻量；生产字段由 Spring 注入，门禁有专门测试 | P2 增加 Spring 上下文的集成测试 |
| TD-11 | 最后一条返修被门禁拦截后没有自动恢复 | 返修流程 | 自动恢复需要结构化返修与按条目重派，属于 P1 范围 | **部分实现 `3f196e8`**：结构化 items 已随返修子任务传递，门禁可逐条报告违规；仍未实现自动按条目重派 |
| TD-12 | 必需章节名/default focus 在代码里有一份硬编码 | `WriterNode.defaultFocus` | 与 P1 `ReportContract` 合并；当前只服务默认 5 章节 | **已实现 `51ae69e`**：`ReportContract.defaultFocus` 统一提供，WriterNode 不再维护副本 |
| TD-13 | 门禁失败的 writer 重试计入 `PlannerNode` 的 writerAgent 节点数，会耗尽 `maxRevisionRounds` | `PlannerNode.generateNext` + 门禁 | 返修守卫统计的是 writer 节点总数；改成区分“格式返工”和“审核返修”会动返修循环与状态机，需要 P1 结构化返修一起做 | **已实现 `1f3acd4`**（2026-12-02）；真实复跑待做 |
| TD-14 | 正文证据断言（如“具备强信源支持”）不在门禁校验范围 | `EvidenceTableValidator`（仅表格） | 正文语义一致性需要 Judge 或结构化证据清单；门禁只做可确定的结构校验 | **部分实现 `51ae69e` + `f22ef06` 确定性降级**：正文宣称强信源但证据表无强项 → 门禁拦截/`EvidenceTableNormalizer` 同步措辞；逐条语义匹配仍由 Judge 负责 |

---

## 4. P0：Writer 落盘前契约门禁（本计划可执行部分）

> 执行状态：已完成并提交 `14b0342`；单测与合并回归 24 绿。2026-12-02 真实验收（`p0-baseline-20261202_185749`）：门禁两次拦截违规稿且未落盘、第三次通过；但门禁重试耗尽返修额度（TD-13），审核后无法返修。验收记录：`benchmark/verify_reviewer16k/verification_contract_gate_2026-12-02.md`。以下 TDD 步骤保留为回溯/复跑记录，checklist 未批量回填。

### 4.1 目标

在 `WriterNode.solve` 调用 `fileStorageService.saveFile` 之前，对生成 HTML 做确定性校验；任一失败即抛异常、不落盘、任务标记失败，并把违规项写进结果文本。

覆盖规则：

1. **必需章节**：复用 `ReportCompletenessChecker`（HTML 闭合、min-chars、required-sections）。
2. **证据强度表**：
   - 任务或上一稿要求证据分级时，报告必须有独立「证据强度」列；
   - 「强」行的交叉验证列不得为「否 / 部分 / 间接」；
   - 「强」行来源不得少于两个（按来源列分割、过滤年份）；
   - 「强」行内不得自述「单一来源 / 同源转载 / 未交叉核验」。
3. **返修不得回退**：任务包含「不得回退 / 已达标项」且上一稿有证据强度列时，新报告必须保留证据强度列。
4. **来源链接基础校验**：若报告声称“已补全链接”，必须出现 `http://` 或 `https://`，不能只有裸域名。
5. **表格基础校验（P1 扩展）**：HTML 表格应含表头；Markdown 分隔行/单元格断行属于渲染层，放到 P1 与输出格式统一处理（P0 不拦截，避免把 Markdown 规则误套到 HTML 表格）。

> 说明：同源转载的语义判断仍由 Judge 负责；P0 只对“可由表格结构判定”的部分做硬校验，避免过度误杀。

### 4.2 新增与修改文件

**Create**
- `src/main/java/com/xtfcg/orchestraresearch/agent/review/EvidenceTableValidator.java`
- `src/main/java/com/xtfcg/orchestraresearch/agent/ReportContractViolationException.java`
- `src/test/java/com/xtfcg/orchestraresearch/agent/review/EvidenceTableValidatorTest.java`
- `src/test/java/com/xtfcg/orchestraresearch/agent/node/WriterNodeContractGateTest.java`

**Modify**
- `src/main/java/com/xtfcg/orchestraresearch/agent/node/WriterNode.java`
- `README.md`

### 4.3 任务与步骤

#### Task P0-1：EvidenceTableValidator

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/agent/review/EvidenceTableValidator.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/agent/review/EvidenceTableValidatorTest.java`

**Interfaces:**
- Produces: `List<String> validate(String html, boolean required)`；`boolean hasStrengthColumn(String html)`。
- Consumes: 无（纯 HTML 解析）。

- [ ] **Step 1: 写失败测试**

`EvidenceTableValidatorTest` 核心用例：

```java
class EvidenceTableValidatorTest {

    private final EvidenceTableValidator validator = new EvidenceTableValidator();

    @Test
    void requiresStrengthColumnWhenTaskAsksForGrading() {
        var problems = validator.validate("<table><tr><th>数据项</th><th>来源</th></tr>"
                + "<tr><td>85%</td><td>掘金</td></tr></table>", true);

        assertThat(problems).anyMatch(p -> p.contains("证据强度"));
    }

    @Test
    void rejectsStrongRowWithPartlyCrossCheckedSource() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>"
                + "<tr><td>岗位翻倍</td><td>智联招聘</td><td>是（部分）</td><td>强</td></tr></table>";

        assertThat(validator.validate(html, true)).anyMatch(p -> p.contains("交叉验证"));
    }

    @Test
    void rejectsStrongRowWithSingleSource() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>"
                + "<tr><td>28%</td><td>掘金网，2025</td><td>是</td><td>强</td></tr></table>";

        assertThat(validator.validate(html, true)).anyMatch(p -> p.contains("来源不足"));
    }

    @Test
    void acceptsStrongRowWithTwoSourcesAndIndependentCrossCheck() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>"
                + "<tr><td>岗位翻倍</td><td>智联招聘、北大国发院</td><td>是</td><td>强</td></tr></table>";

        assertThat(validator.validate(html, true)).isEmpty();
    }

    @Test
    void detectsContradictingRemarkOnStrongRow() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>证据强度</th><th>备注</th></tr>"
                + "<tr><td>85%</td><td>掘金、CSDN、36氪</td><td>强</td><td>单一来源，未经交叉核验</td></tr></table>";

        assertThat(validator.validate(html, true)).anyMatch(p -> p.contains("单一来源"));
    }
}
```

- [ ] **Step 2: 跑测试确认失败**

```bash
mvn -Dtest=EvidenceTableValidatorTest test
```

Expected: `COMPILATION ERROR`（`EvidenceTableValidator` 不存在）。

- [ ] **Step 3: 实现校验器**

```java
package com.xtfcg.orchestraresearch.agent.review;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 证据强度表确定性校验：要求分级时必须有独立「证据强度」列；
 * 「强」行不得是单一/同源来源，也不得在交叉验证列写“否/部分/间接”。
 */
@Component
public class EvidenceTableValidator {

    private static final Pattern TABLE = Pattern.compile("<table.*?</table>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ROW = Pattern.compile("<tr.*?</tr>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CELL = Pattern.compile("<t[dh][^>]*>(.*?)</t[dh]>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SOURCE_SPLIT = Pattern.compile("[、,，/;；\\s]+");

    public List<String> validate(String html, boolean required) {
        var problems = new ArrayList<String>();
        boolean foundStrengthColumn = false;
        for (var table : all(html, TABLE)) {
            var rows = rows(table);
            if (rows.isEmpty()) {
                continue;
            }
            int strengthCol = indexOf(rows.get(0), "证据强度");
            if (strengthCol < 0) {
                continue;
            }
            foundStrengthColumn = true;
            int sourceCol = indexOf(rows.get(0), "来源");
            int crossCol = indexOfAny(rows.get(0), "交叉", "核验");
            for (int r = 1; r < rows.size(); r++) {
                var cells = rows.get(r);
                var strength = cell(cells, strengthCol);
                if (!strength.contains("强")) {
                    continue;
                }
                if (crossCol >= 0) {
                    var cross = cell(cells, crossCol);
                    if (cross.contains("否") || cross.contains("部分") || cross.contains("间接")) {
                        problems.add("证据强度表第 " + (r + 1) + " 行标「强」但交叉验证为「" + cross + "」");
                    }
                }
                if (sourceCol >= 0) {
                    var sources = sources(cell(cells, sourceCol));
                    if (sources.size() < 2) {
                        problems.add("证据强度表第 " + (r + 1) + " 行标「强」但来源不足两个独立信源");
                    }
                }
                if (cells.stream().anyMatch(c -> c.contains("单一来源") || c.contains("同源转载")
                        || c.contains("未交叉核验"))) {
                    problems.add("证据强度表第 " + (r + 1) + " 行标「强」但行内自述单一来源或同源转载");
                }
            }
        }
        if (required && !foundStrengthColumn) {
            problems.add("任务要求保留证据强度分级，但报告中缺少独立「证据强度」列");
        }
        return problems;
    }

    public boolean hasStrengthColumn(String html) {
        return all(html, TABLE).stream().map(this::rows).filter(r -> !r.isEmpty())
                .anyMatch(rows -> indexOf(rows.get(0), "证据强度") >= 0);
    }

    private List<String> all(String html, Pattern pattern) {
        var result = new ArrayList<String>();
        var matcher = pattern.matcher(StrUtil.nullToEmpty(html));
        while (matcher.find()) {
            result.add(matcher.group());
        }
        return result;
    }

    private List<List<String>> rows(String table) {
        var rows = new ArrayList<List<String>>();
        var rowMatcher = ROW.matcher(table);
        while (rowMatcher.find()) {
            var cells = new ArrayList<String>();
            var cellMatcher = CELL.matcher(rowMatcher.group());
            while (cellMatcher.find()) {
                cells.add(HtmlUtil.cleanHtmlTag(cellMatcher.group(1)).replace(' ', ' ').trim());
            }
            if (!cells.isEmpty()) {
                rows.add(cells);
            }
        }
        return rows;
    }

    private int indexOf(List<String> header, String keyword) {
        for (int i = 0; i < header.size(); i++) {
            if (header.get(i).contains(keyword)) {
                return i;
            }
        }
        return -1;
    }

    private int indexOfAny(List<String> header, String... keywords) {
        for (String keyword : keywords) {
            int index = indexOf(header, keyword);
            if (index >= 0) {
                return index;
            }
        }
        return -1;
    }

    private String cell(List<String> cells, int index) {
        return index >= 0 && index < cells.size() ? cells.get(index) : "";
    }

    private LinkedHashSet<String> sources(String raw) {
        var result = new LinkedHashSet<String>();
        for (String token : SOURCE_SPLIT.split(StrUtil.nullToEmpty(raw))) {
            var value = token.trim();
            if (value.isEmpty() || value.matches("\\d+") || value.matches("\\d{4}.*")) {
                continue;
            }
            result.add(value.toLowerCase(Locale.ROOT));
        }
        return result;
    }
}
```

- [ ] **Step 4: 跑测试确认通过**

```bash
mvn -Dtest=EvidenceTableValidatorTest test
```

Expected: `BUILD SUCCESS`，5 个用例通过。

#### Task P0-2：Writer 落盘前门禁

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/agent/ReportContractViolationException.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/node/WriterNode.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/agent/node/WriterNodeContractGateTest.java`

**Interfaces:**
- Consumes: `EvidenceTableValidator.validate(String, boolean)`、`ReportCompletenessChecker.check(String)`、`FileStorageService.getFileBytes(String)`。
- Produces: `ReportContractViolationException(String agentName, List<String> problems)`；Writer 在保存前调用 `validateReportContract(String task, String html)`。

- [ ] **Step 1: 写失败测试**

```java
class WriterNodeContractGateTest {

    private static final String PREVIOUS_ID = "df58727edb11497f979220ba92586894";

    private static final String PREVIOUS_WITH_COLUMN = """
            <html><body>
            <h2>研究背景</h2><p>背景</p>
            <h2>核心结论</h2><p>结论</p>
            <h2>关键发现</h2><p>发现</p>
            <h2>不足与风险</h2><p>风险</p>
            <h2>建议</h2><p>建议</p>
            <table>
              <tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>
              <tr><td>85%</td><td>掘金</td><td>否</td><td>弱</td></tr>
            </table>
            </body></html>
            """;

    private static final String NEW_WITHOUT_COLUMN = """
            <html><body>
            <h2>研究背景</h2><p>背景</p>
            <h2>核心结论</h2><p>结论</p>
            <h2>关键发现</h2><p>发现</p>
            <h2>不足与风险</h2><p>风险</p>
            <h2>建议</h2><p>建议</p>
            <table>
              <tr><th>数据项</th><th>原始来源</th><th>备注</th></tr>
              <tr><td>岗位翻倍</td><td>智联招聘</td><td>标注为“强”</td></tr>
            </table>
            </body></html>
            """;

    @Test
    void revisionDroppingEvidenceColumnFailsBeforeSave() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(NEW_WITHOUT_COLUMN, "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.getFileBytes(PREVIOUS_ID))
                .thenReturn(PREVIOUS_WITH_COLUMN.getBytes(StandardCharsets.UTF_8));

        var writer = writer(model, storage);
        var result = writer.solveTask("第2轮返修：已达标项（证据强度列）不得回退。文件ID:" + PREVIOUS_ID);

        assertThat(result).contains("报告契约校验失败").contains("证据强度");
        verify(storage, never()).saveFile(any(byte[].class));
    }

    @Test
    void compliantReportWithColumnIsSaved() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(PREVIOUS_WITH_COLUMN, "stop"));
        var storage = mock(FileStorageService.class);
        when(storage.getFileBytes(PREVIOUS_ID))
                .thenReturn(PREVIOUS_WITH_COLUMN.getBytes(StandardCharsets.UTF_8));
        when(storage.saveFile(any(byte[].class))).thenReturn("new-report-id");
        when(storage.generateOpenUrl("new-report-id"))
                .thenReturn("http://localhost:8090/content/open/new-report-id");

        var writer = writer(model, storage);
        var result = writer.solveTask("第2轮返修：已达标项（证据强度列）不得回退。文件ID:" + PREVIOUS_ID);

        verify(storage).saveFile(any(byte[].class));
        assertThat(result).contains("new-report-id");
    }

    private static WriterNode writer(ChatModel model, FileStorageService storage) {
        var writer = new WriterNode(mock(MessageSession.class));
        ReflectionTestUtils.setField(writer, "chatClient", ChatClient.builder(model).build());
        ReflectionTestUtils.setField(writer, "promptManagement", prompts());
        ReflectionTestUtils.setField(writer, "fileStorageService", storage);
        ReflectionTestUtils.setField(writer, "sectionedEnabled", false);
        ReflectionTestUtils.setField(writer, "completenessChecker",
                new ReportCompletenessChecker(props()));
        ReflectionTestUtils.setField(writer, "evidenceTableValidator", new EvidenceTableValidator());
        var cfg = new ModelConfig.BaseModelConfig();
        cfg.setStream(false);
        ReflectionTestUtils.setField(writer, "modelConfig", cfg);
        return writer;
    }

    private static ReportProperties props() {
        var props = new ReportProperties();
        props.setMinChars(0);
        return props;
    }

    private static PromptManagement prompts() {
        var prompts = mock(PromptManagement.class);
        when(prompts.getPrompt(Constant.Prompts.REPORT_WRITER_SYSTEM)).thenReturn("writer-system");
        when(prompts.getPrompt(Constant.Prompts.FINAL_REPORT_GENERATOR)).thenReturn("writer-user {task}");
        return prompts;
    }

    private static ChatResponse response(String text, String finishReason) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(text),
                        ChatGenerationMetadata.builder().finishReason(finishReason).build())))
                .build();
    }
}
```

> imports 参考 `WriterSectionedTest`，另加 `ReportProperties`、`ReportCompletenessChecker`、`EvidenceTableValidator`。

- [ ] **Step 2: 跑测试确认失败**

```bash
mvn -Dtest=WriterNodeContractGateTest test
```

Expected: 断言失败（当前 Writer 会保存文件，不抛契约异常）。

- [ ] **Step 3: 实现异常与门禁**

`ReportContractViolationException`：

```java
package com.xtfcg.orchestraresearch.agent;

import java.util.List;

/**
 * Writer 落盘前契约校验失败：携带逐条违规项，禁止保存不合规报告。
 */
public class ReportContractViolationException extends RuntimeException {

    private final String agentName;
    private final List<String> problems;

    public ReportContractViolationException(String agentName, List<String> problems) {
        super(agentName + " 报告契约校验失败：" + String.join("；", problems));
        this.agentName = agentName;
        this.problems = List.copyOf(problems);
    }

    public String getAgentName() {
        return agentName;
    }

    public List<String> getProblems() {
        return problems;
    }
}
```

`WriterNode` 新增字段与调用：

```java
    @Resource
    private ReportCompletenessChecker completenessChecker;
    @Resource
    private EvidenceTableValidator evidenceTableValidator;
```

在 `solve` 的 `extractHtml` 与 `saveFile` 之间插入：

```java
        this.validateReportContract(task, html);
```

新增方法：

```java
    /**
     * 落盘前契约门禁：必需章节、证据强度表、返修不得回退、来源/表格基础校验。
     * 失败抛异常，不保存文件，由 BaseAgent 标记任务失败。
     */
    private void validateReportContract(String task, String html) {
        var problems = new ArrayList<String>();
        if (this.completenessChecker != null) {
            var result = this.completenessChecker.check(html);
            if (!result.passed()) {
                problems.addAll(result.problems());
            }
        }
        if (this.evidenceTableValidator != null) {
            var previousHtml = readPreviousReport(task);
            boolean evidenceGradingRequired = task.contains("证据强度") || task.contains("证据分级")
                    || task.contains("不得回退")
                    || this.evidenceTableValidator.hasStrengthColumn(previousHtml);
            problems.addAll(this.evidenceTableValidator.validate(html, evidenceGradingRequired));
        }
        if (html.contains("已补全") && html.contains("链接")
                && !html.contains("http://") && !html.contains("https://")) {
            problems.add("报告声称已补全链接，但没有可点击 URL");
        }
        if (!problems.isEmpty()) {
            throw new ReportContractViolationException(name(), problems);
        }
    }

    private String readPreviousReport(String task) {
        if (this.fileStorageService == null) {
            return "";
        }
        var matcher = Pattern.compile("(?:报告文件ID|文件ID)[:：]\\s*([0-9a-f]{32})").matcher(StrUtil.nullToEmpty(task));
        String id = null;
        while (matcher.find()) {
            id = matcher.group(1);
        }
        if (id == null) {
            return "";
        }
        var bytes = this.fileStorageService.getFileBytes(id);
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }
```

`WriterNode` 需要新增 import：`ReportCompletenessChecker`、`EvidenceTableValidator`、`ReportContractViolationException`、`Pattern`。

- [ ] **Step 4: 跑测试确认通过**

```bash
mvn -Dtest=WriterNodeContractGateTest test
```

Expected: `BUILD SUCCESS`；不合规稿不落盘，合规稿仍保存。

#### Task P0-3：回归与文档

- [ ] **Step 1: 跑受影响回归**

```bash
mvn -Dtest=EvidenceTableValidatorTest,WriterNodeContractGateTest,WriterNodeOutlineContractTest,WriterSectionedTest,ReportCompletenessCheckerTest,ReviewerNodeCompletenessTest test
```

Expected: `BUILD SUCCESS`。

- [ ] **Step 2: README 增加门禁说明**

在「已知约束」中新增：

```markdown
- **Writer 落盘前契约门禁**：报告保存前确定性校验必需章节、证据强度表（要求分级时必须有独立列；「强」行不得为单一/同源来源或“否/部分/间接”交叉验证）、返修「不得回退」项与来源链接/表格结构；失败不落盘、任务按失败收尾，结果文本列出违规项。
```

- [ ] **Step 3: Commit**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/agent/review/EvidenceTableValidator.java \
        src/main/java/com/xtfcg/orchestraresearch/agent/ReportContractViolationException.java \
        src/main/java/com/xtfcg/orchestraresearch/agent/node/WriterNode.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/review/EvidenceTableValidatorTest.java \
        src/test/java/com/xtfcg/orchestraresearch/agent/node/WriterNodeContractGateTest.java \
        README.md
git commit -m "fix(report): 落盘前校验证据分级与返修回退"
```

### 4.4 P0 验收标准

- **失败 fixture**：把 12-01 最终稿 `8c10e5e...` 的 HTML 交给门禁，必须报「缺少独立证据强度列」；把含证据强度列但「强」行为同源/间接的变体交给门禁，必须报交叉验证违规。
- **通过 fixture**：第 1 轮返修稿 `df58727e...` 必须通过门禁（单一来源全弱）。
- **不落盘**：门禁失败时 `saveFile` 从未被调用；任务结果包含 `报告契约校验失败` 与逐条违规项。
- **不误杀**：不含证据表、且任务未要求分级的普通报告正常保存。
- **单测**：`EvidenceTableValidatorTest` 5 个用例 + `WriterNodeContractGateTest` 2 个用例全绿；受影响回归全绿。
- **真实运行**：任意一次真实任务的最终交付不得出现“任务声称交付但报告违反硬契约”；若门禁拦截，任务收尾必须明确列出违规项。

### 4.5 P0 风险与回滚

- **误杀风险**：证据表表头可能是「证据级别」「可信度」而非「证据强度」；来源列可能缺失。缓解：首版只认「证据强度」列；未命中列时不误判；后续可按实际输出扩展别名。
- **来源计数误判**：来源列混入日期/机构缩写。缓解：过滤纯数字与年份 token；同源转载的语义判断仍交给 Judge；门禁只拦截可确定的结构问题。
- **最后一轮返修被门禁拦截导致任务失败**：这是预期行为（不交付不合规稿）；P1 结构化返修会降低发生频率。
- **回滚**：删除 `validateReportContract` 调用即可恢复原行为；校验器为独立组件，不影响其他路径。

---

## 5. P1：单一契约源 + 结构化返修

### 5.1 `ReportContract`（单一事实源）

> 执行状态：已完成并提交 `dbcd319`（2026-12-02）；`ReportContractTest` 3 用例。

**Create:** `src/main/java/com/xtfcg/orchestraresearch/agent/review/ReportContract.java`

- 实际实现为 `@Component`（非 record），构造注入 `ReportProperties`；暴露 `requiredSections()`、`sectionAliases()`、`renderForPrompt()`、`renderForSectionPrompt()`。
- `ReportProperties` 继续绑定 `xtfcg.ai.report.*`，是唯一配置源；`ReportContract` 是提示词渲染视图。
- `PromptManagement` 从 `ReportContract` 取渲染文本；`ReportCompletenessChecker` / `WriterNode` 继续直接用 `ReportProperties`（同一配置源，无副本）。
- 优先级文本固定为：**硬契约 > Reviewer 建议 > Planner 任务 > 风格优化**。

### 5.2 提示词运行时注入

> 执行状态：已完成并提交 `dbcd319`；`PromptManagementContractTest` 4 用例 + `PromptManagementTest` 6 用例；受影响回归 44 绿。

- `ReportWriterOutlineSystem.txt`、`ResearchPlannerSystem.txt`、`QualityReviewerPrompt.txt` 使用 `{{REPORT_CONTRACT}}`；`ReportWriterSectionSystem.txt` 使用 `{{REPORT_SECTION_CONTRACT}}`；四份提示词中的硬编码契约段落已删除。
- `PromptManagement.getPrompt(String)` 加载后替换占位符；不含占位符的提示词逐字返回；占位符存在但 `ReportContract` 未注入时直接抛异常，避免未渲染规则流向模型。
- 单元测试：断言四个提示词渲染后包含配置中的必需章节/证据规则；`ReportProperties` 改 `requiredSections` 后渲染同步变化；Researcher/Analyst 提示词不含硬契约文本。

### 5.3 结构化返修清单

> 执行状态：已完成并提交 `3f196e8`（2026-12-02）；`RevisionItemsTest` 6 + Planner 追加 2 + Writer must_keep 2 用例；合并回归 90 绿。

Reviewer 输出新增：

```json
"revision_items": [
  {"id": "R1", "type": "must_keep", "target": "evidence_table", "instruction": "保留独立证据强度列"},
  {"id": "R2", "type": "must_change", "target": "核心结论", "instruction": "分点回答用户两问"}
]
```

- Reviewer 提示词要求不通过时输出 `revision_items`（通过时可为空数组）；缺失时按旧逻辑兼容。
- Planner **由代码确定性追加**：审核失败后的首个 writer 子任务末尾追加 `REVISION_ITEMS:` 块，内容来自 Reviewer JSON 的 `revision_items`；不依赖 Planner LLM 原样复制。
- Writer 门禁解析该块，逐条机械校验 `must_keep`：`evidence_table`（必须有独立证据强度列）、`required_sections`（完整性检查）、`source_links`（必须有可点击 URL）；未知 target 仅告警。
- 返修上限内若门禁失败，Planner 收到明确违规项，可针对性再派发；不再出现“整篇重写但丢项”。

### 5.4 返修额度与门禁解耦（2026-12-02 验收新增）

> 执行状态：已完成并提交 `1f3acd4`（2026-12-02）；`PlannerRevisionGuardTest` 6 用例 + Planner 回归 36 绿。配置项 `xtfcg.ai.revision.max-contract-retries` 默认 2；writerAgent 安全上限 `(1+max-rounds)*(1+max-contract-retries)`。

真实验收发现：两次门禁失败作为 writerAgent 节点计入 `PlannerNode.generateNext` 的返修守卫，导致审核不通过后无法返修（TD-13）。P1 必须解耦：

- **方案 A（推荐）**：Planner 返修守卫只统计“审核结果 passed=false 后的 writer 返修”，门禁失败不计入 `maxRevisionRounds`；门禁失败使用独立的格式返工上限（如 2 次），防止无限重试。
- **方案 B**：Writer 在 `ReportContractViolationException` 后内部重试（最多 2 次），不向 Planner 暴露新的 writer 节点；失败后再返回明确错误。

验收：
- 复现 12-02 场景：两次门禁失败 + 第三次通过 + Reviewer `passed=false` → 仍允许 1 次审核返修。
- 格式返工有独立上限，不能无限循环。
- 审核返修仍受 `maxRevisionRounds` 限制。

### 5.5 P1 验收标准

- 四个提示词中不再出现硬编码的必需章节/证据分级副本；`grep` 只能找到 `{{REPORT_CONTRACT}}`。
- 修改 `xtfcg.ai.report.required-sections` 后，大纲、Writer、Planner、Reviewer 行为一致（单测断言渲染结果）。
- 返修任务必须携带结构化 `revision_items`；`must_keep` 项在 P0 门禁中有对应校验。
- 12-01 场景（末版删列）在返修途中被门禁拦截并回报具体条目，而不是终审才发现。
- 12-02 场景（门禁重试后审核不通过）仍能执行 1 次审核返修；格式返工不会耗尽审核返修额度。

---

### 5.6 弱模型 Writer 确定性降级（2026-12-02 真实验收新增）

> 执行状态：已实现并提交 `f22ef06`（2026-12-02）；`EvidenceTableNormalizerTest` 4 用例 + Writer 门禁回归 6 用例；合并回归 117 绿。

**背景**：模型约定规划/评审用强模型、采集/写作用弱模型；`deepseek-flash` 作为 Writer 无法稳定遵守证据强度表，真实运行出现 41 次「强 + 单一来源/同源转载」。

**方案**：Writer 落盘前调用 `EvidenceTableNormalizer`：

- 证据表中「强」且满足任一条件的行，确定性降为「中」并追加说明：交叉验证为否/部分/间接、来源不足两个、行内自述单一来源/同源转载/未交叉核验；
- 若降级后证据表已无「强」行，正文「具备强信源支持 / 强信源支持 / 强证据支持」替换为「…（证据等级见证据表）」；
- 合法「强」行保持不变；结构性缺列/缺链接/缺章节仍由门禁拦截。

**验收**：
- `EvidenceTableNormalizerTest` 4 用例：单一来源强行、部分交叉验证、合法强行、无表格正文；
- `WriterNodeContractGateTest`：违规强行/正文强信源在保存前被规范化，结构性问题仍失败；
- 真实任务中弱模型 Writer 不再因「强+单一来源」反复失败；
- 不自动提升证据等级、不编造来源、不改写其他正文内容。

## 6. P2：契约 canary + 运行记分卡

### 6.1 目录与用例

> 执行状态：已交付（2026-12-02，`benchmark/contract_canary/`，按用户习惯未提交）；5 个 fixture + `_contract.json` 契约镜像。

**Create:** `benchmark/contract_canary/`

| Fixture | 输入 | 断言 |
|---|---|---|
| `outline-conflict.json` | 6 章骨架（缺研究背景/核心结论） | 输出大纲包含全部必需章节 |
| `evidence-single-source.json` | 单一来源证据数据 | 输出证据表无「强」行 |
| `revision-must-keep.json` | 上一稿有证据强度列 + “不得回退”任务 | 输出保留独立证据强度列 |
| `source-links.json` | 要求补全链接的任务 | 输出含 `http(s)://`，无裸域名声明 |
| `table-render.json` | 要求证据表 | 表头/分隔行完整、单元格无换行 |

### 6.2 运行脚本

> 执行状态：已交付；默认 dry-run、`--live` 才调用模型；`test_contract_canary.py` 9 个用例通过（不调用 LLM）。

**Create:** `benchmark/contract_canary/run_contract_canary.py`

- 读取 fixture（system/user/model/max_tokens/assertions）。
- 调用 DashScope OpenAI 兼容端点。
- 断言类型：`contains`、`not_contains`、`regex`、`table_has_column`、`table_no_strong_single_source`。
- 输出每个用例 PASS/FAIL 与失败详情；全部通过退出 0。

命令：

```bash
python benchmark/contract_canary/run_contract_canary.py
```

预期：5 个用例全 PASS，单次总耗时 < 5 分钟。

### 6.3 运行记分卡

> 执行状态：已接入 `analyze_langfuse_run.py`（`## 6. 契约记分卡`）；`test_contract_canary.py` 含记分卡集成测试。

修改 `benchmark/analyze_langfuse_run.py`：

- 报告章节检查增加证据强度表检查（复用 Python 版规则）。
- 新增「契约记分卡」：必需章节、证据分级、返修回退、来源链接、表格渲染逐项 PASS/FAIL。
- 输出 `contract_scorecard` 段，便于每次运行后直接看哪条契约被破坏。

### 6.4 P2 验收标准

- 5 个 canary 全部可独立运行；输出明确的 PASS/FAIL（工具已交付；`--live` 全 PASS 待用户确认额度后执行）。
- 修改任一提示词或切换模型后，先跑 canary 再跑整任务。
- 运行记分卡能指出具体失败规则，不再只看总分（已接入）。
- canary 总耗时 < 5 分钟，不依赖完整 Spring 上下文。
- 安全默认：不加 `--live` 不发任何模型请求；dry-run + 11 个 Python 单测通过。
- 已知样本（纯函数，不调用 LLM）：`8c10e5e` 在 `evidence_required=true` 时「证据强度表」FAIL；`df58727e` 全 PASS；`97dc16c` 命中「正文强信源一致性」FAIL。

---

## 7. P3：模型与流程稳健性

### 7.1 模型切换清单

**Modify:** `README.md` 或 `docs/superpowers/` 新增清单：

1. 流式/非流式协议验证（首个事件时间、finish_reason）。
2. JSON 输出与 max_tokens（16k）验证。
3. 证据分级 canary。
4. 额度/鉴权错误探测（403/401 快速失败）。
5. 主/备候选顺序与降级路径确认。

### 7.2 Writer 模型评估

> 已由用户模型约定定稿：规划/评审使用强模型、采集/写入使用弱模型；不再做 Writer 切强模型的评估。
> Writer 弱模型的遵从性问题由 `EvidenceTableNormalizer`（`f22ef06`）兜底。

- 原计划对比 qwen-flash 与 qwen4-max 的内容不再执行；保留为历史设计。

### 7.3 失败可解释

- 任务收尾与日志输出契约违规项（P0 异常已携带）。
- Planner `done` 文本必须列出未通过的契约项，而不是只给分数。

### 7.4 P3 验收标准

- 模型切换前必须完成清单并留存结果。
- Writer 模型选择已按用户约定定稿（强规划/评审、弱采集/写入）；无需再做模型切换评估。
- 任意契约失败都能在任务结果中看到具体规则与条目。

---

## 8. 全局验收标准

### 8.1 通过标记（全部满足才算通过）

**P0 通过标记**
1. 单测：`EvidenceTableValidatorTest` 5/5、`WriterNodeContractGateTest` 2/2；合并回归 24/24 绿。
2. 失败 fixture：`8c10e5e...` 的 HTML 交给门禁 → 返回「缺少独立「证据强度」列」；含证据列但同源/间接标强的变体 → 返回交叉验证/来源不足违规。
3. 通过 fixture：`df58727e...`（单一来源全弱）与 `53b15529...`（无证据表、任务未要求）→ 0 违规。
4. 不落盘：门禁失败时 `FileStorageService.saveFile` 从未调用；任务 `isFailed=true`，结果文本包含 `报告契约校验失败` 与违规项。
5. 真实运行（执行时）：最终成功交付的报告不违反硬契约；若门禁拦截，任务结果列出具体违规项。
6. 性能：单次报告门禁耗时 < 200ms（30~100KB HTML；用单测或日志采样）。
7. 影响范围：改动仅限 3.1 表中列出的类/文件；Researcher/Analyst/RAG/记忆/WS 无改动。
8. 既有回归：Writer/Reviewer/Completeness/大纲契约现有 17 个用例全绿。

**P1 通过标记**
1. 4 个提示词中不再有硬编码契约副本，只保留占位符；`grep` 可验证（已由 `dbcd319` 的 `PromptManagementContractTest` 覆盖）。
2. 修改 `xtfcg.ai.report.required-sections` 后，大纲/Writer/Planner/Reviewer 渲染结果同步变化（单测；已覆盖）。
3. Reviewer 输出携带 `revision_items`；must_keep 项在 P0 门禁中有对应校验；缺 `revision_items` 时按旧逻辑兼容（已由 `3f196e8` 的 `RevisionItemsTest`、`PlannerRevisionGuardTest`、`WriterNodeContractGateTest` 覆盖）。
4. PromptManagement 注入后，Researcher/Analyst 等不含占位符的提示词逐字不变（回归断言；已覆盖）。
5. 12-02 场景（两次门禁失败 + 第三次通过 + Reviewer 不通过）仍允许 1 次审核返修；格式返工有独立上限（已由 `1f3acd4` 的 `PlannerRevisionGuardTest` 覆盖，真实复跑待做）。
6. TD-12 `defaultFocus` 由 `ReportContract` 提供；TD-14 至少覆盖「正文宣称强信源但证据表无强项」（已由 `51ae69e` 覆盖）；弱模型 Writer 的违规强行由 `EvidenceTableNormalizer` 确定性降级（`f22ef06`）。
7. P2 canary 与 P0 fixture 全绿。

**P2 通过标记**
1. 5 个 canary 全 PASS，总耗时 < 5 分钟。
2. 运行记分卡逐项输出必需章节/证据分级/返修回退/来源链接/表格渲染 PASS/FAIL。
3. 已知失败样本（`8c10e5e`）在 `evidence_required=true` 时命中「证据强度表」FAIL；合规样本（`df58727e`）全 PASS；`53b15529` 在任务未要求分级时 N/A 通过（纯函数已验证）。

**P3 通过标记**
1. 模型切换清单全部完成（流式、JSON、16k、证据分级、403/401 快速失败、降级路径）。
2. Writer 模型对比有数据：单章长度、must_keep 保留率、表格稳定性、token 成本。
3. 契约失败在任务结果/日志中可定位到规则与条目。

### 8.2 判定失败指标（任一命中即不通过）

**P0 失败指标**
1. 误杀：`df58727e` 或 `53b15529` 被门禁拦截。
2. 漏判：`8c10e5e` 未被拦截。
3. 违规落盘：门禁失败但 `saveFile` 被调用，或任务被标记成功。
4. 真实运行出现“任务 success 但报告违反硬契约”。
5. 非证据类普通报告（无证据表、任务未要求）被误拦。
6. 受影响回归失败，或现有 17 个定向用例出现回归。
7. 门禁引入 NPE/异常导致 Writer 无法生成任何报告（新单测未覆盖到）。
8. 单次门禁耗时 > 200ms（性能不达标，需排查）。
9. 改动溢出 3.1 影响范围（例如修改 ReAct 核心循环、RAG、记忆）且未说明。

**P1 失败指标**
1. 提示词仍存在硬编码契约副本；配置改动未全链路生效。
2. Researcher/Analyst 等无关提示词被注入逻辑改变（回归断言失败）。
3. `revision_items` 缺失、被静默丢弃或 must_keep 未校验。
4. P0 门禁因 schema 变更出现误杀/漏判。
5. 门禁失败仍耗尽审核返修额度，或解耦后出现无限格式重试。
6. `defaultFocus` 仍硬编码在 `WriterNode`，或「正文宣称强信源但证据表无强项」未被拦截。

**P2 失败指标**
1. 任一 canary 误通过（不合规输出通过断言）或误失败（合规输出被断言拒绝）。
2. canary 总耗时 > 5 分钟。
3. 记分卡漏掉任一契约项，或对 `8c10e5e` 全 PASS。

**P3 失败指标**
1. 模型切换未完成清单。
2. Writer 模型切换后 must_keep 保留率低于基线或成本不可接受且未记录决策。
3. 契约失败无法在结果/日志中定位。

### 8.3 分阶段验收记录要求

- 每次验收留存：命令、输出摘要、fixture 路径、真实运行 conversationId、Langfuse 分析文件。
- P0 记录写入 `benchmark/verify_reviewer16k/verification_contract_gate_2026-12-02.md`。
- 未达到通过标记或命中任一失败指标时，不进入下一阶段。

---

## 9. 风险与回滚

- **门禁误杀**：证据表表头/来源列格式变化可能导致误判。缓解：只对确认的列名生效；未命中不拦截；后续用真实输出扩展别名。
- **门禁导致最后一轮任务失败**：预期行为（不交付不合规稿）；P1 结构化返修降低频率。
- **提示词注入改变既有行为**：`{{REPORT_CONTRACT}}` 渲染失败时回退原模板；先在 canary 验证。
- **P1 结构化返修改动面大**：按阶段提交，先注入契约对象，再改 Reviewer/Planner/Writer 协议；每步保留回滚点。
- **回滚**：P0 删除 `validateReportContract` 调用；P1 保留原提示词副本一个版本；P2 canary 不参与运行时；P3 仅文档/评估。

---

## 10. Out of Scope

- 验证报告中的每一条事实是否真实（仍由 Judge + 采集链路负责）。
- 重写全部提示词或重构 Agent 架构。
- 前端展示、状态栏交互改动。
- 模型微调/训练。
- 自动提升证据等级或编造来源；本次只做保守降级（强→中）与正文措辞同步，其他正文内容不自动改写。

---

## 11. 执行顺序

1. **P0**（本计划 Task P0-1 ~ P0-3）：先落地证据表门禁与 Writer 落盘前校验，覆盖 12-01 失败模式。
2. **P1**：契约单一来源 + 提示词注入 + 结构化返修；治理“每次新问题”的根因。
3. **P2**：canary + 记分卡；让后续改动快速可验证。
4. **P3**：按模型/流程需要执行，不阻塞主线。

P0 完成后先跑 12-01 的两个 fixture 与一次真实任务验收；P1 开始前重新评估是否需要调整门禁规则。

---

## 12. 当前进度快照（2026-12-03）

### 12.1 总体状态

| 阶段 | 状态 | 说明 |
|---|---|---|
| **P0** Writer 落盘门禁 | ✅ 完成 `14b0342` | 真实验收已完成（qwen4-max，门禁两次拦截违规稿且未落盘） |
| **P1** 契约/结构化返修 | ✅ 核心完成 | `1f3acd4` TD-13、`dbcd319` ReportContract、`3f196e8` 结构化 items、`51ae69e` TD-12/14、`f22ef06` 证据表降级 |
| **P1 遗留** | ⏳ 2 项 | TD-6 上一稿逐行对比（挂起等 TD-1）；TD-14 逐条语义（由 Judge 负责） |
| **P2** canary/记分卡 | 🟡 工具完成 | dry-run + 11 个 Python 单测 + 记分卡已交付；`--live` 5 个 canary 未跑 |
| **P3** 模型/流程 | ⚪ 按需 | Writer 模型评估已按用户约定关闭；失败可解释/返修策略为可选 |

### 12.2 代码与配置现状

- HEAD：`528ce06 docs: 模型配置换回百炼`（代码修复均已提交）。
- 模型配置（`application.yaml` 本地未提交）：
  - `agent-model` = `qwen-flash`（百炼）
  - `plan-model` = `qwen4-max`（百炼）
  - 备用：`dashscope-main-fallback`（qwen3.8-max-0902）/ `dashscope-plan-fallback`（deepseek-v4.1-flash）
- 保留的兼容修复（对任何模型都适用）：
  - `8b3795e` 缺 `current_state` 时继续执行 action
  - `2a09fb6` 解包 `{"arguments":"<json>"}` 嵌套工具参数
  - `f22ef06` 证据表确定性降级（强→中，同步正文措辞）
- 测试：最近合并回归 117 绿 + ReAct 22 绿（有重叠；相关定向用例全绿）。
- 应用已停止，8090 已释放。

### 12.3 真实运行结论

- DeepSeek 四轮：
  - 首轮 Planner `current_state` 为空空转；已修。
  - 第四轮 `p0-baseline-20261202_234226` **pipeline 跑通**：58 次调用全 primary，报告 `e77bf2c3...` 落盘，终审 79 分未过（差 1 分）。
- 终审仅剩内容问题：畸形来源 URL、通义灵码/Sonar 缺链接、证据分级定义口径。
- 之后已按用户要求换回百炼 qwen；换回后尚未再跑真实任务。

### 12.4 未完成事项（下次继续）

**主线 3 项（按优先级）**
1. 来源 URL 确定性修复（`199it` 畸形 URL、通义灵码、Sonar）——终审 79 分主要扣分项。
2. Reviewer 证据分级定义对齐（以 `ReportContract` 为准）。
3. P2 `--live` 契约 canary 5 个全 PASS（需确认额度后执行）。

**技术债 10 项未完全关闭**
- 未做 7：TD-1 结构化证据清单、TD-4 完整性检查去重、TD-5 门禁与 `report.enabled` 语义、TD-6 上一稿逐行对比、TD-7 表格格式统一、TD-8 URL 可访问性/格式、TD-10 Spring 上下文集成测试。
- 部分 3：TD-2（字符串兜底）、TD-11（无自动按条目重派）、TD-14（Judge 负责逐条语义）。

**真实运行新增**
- Researcher `AgentOutput 参数解析失败` 5 次（非阻塞，任务继续）；可复用参数解包/重试逻辑处理。

### 12.5 下次开工检查

- `application.yaml` 仍为本地未提交配置，启动前确认 `DASH_SCOPE_API_KEY`。
- 应用未运行；先确认 8090 空闲与内存。
- 真实任务/`--live` canary 仍先确认额度与用户授权。
