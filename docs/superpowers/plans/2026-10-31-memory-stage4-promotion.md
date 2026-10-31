# 记忆模块 v2 第四阶段（晋升）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 实现任务结束后的记忆候选提取与确定性准入裁决（含偏好），用单测覆盖设计稿要求的六类演示场景；本阶段只产出候选与裁决，不写长期存储。

**Architecture:** `MemoryCandidateExtractor` 把模型候选、`TaskState.facts`、任务结果（情景记忆）、`SessionState.activeConstraints` 中的用户明确约束合并成 `MemoryCandidate` 列表，并补齐服务端解析的 `candidateId/origin*/ownerKey/observedAt`。`DefaultAdmissionService` 按固定顺序执行 8 条纯规则，逐条产出 `RuleResult`，全部通过才 `ACCEPT`。`DefaultPromotionService` 串起提取与裁决，返回 `PromotionResult`；Stage 5 只消费 accepted 候选。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Lombok · Hutool · JUnit 5 · Mockito · AssertJ

**执行状态：** Stage 4 已完成（2026-10-31），5 个 Task 全部提交；定向测试 41 个用例 + 上下文回归 2 个用例通过。

## Global Constraints

- Java 17；Spring Boot 3.5.14；沿用 Stage 1-3 已提交的 `memory.api` 契约。
- 准入规则**确定性、不调用 LLM**；规则顺序固定，8 条规则**全部执行**并逐条记录 `RuleResult`，全部通过才接受。
- 模型不能直接写长期记忆/偏好；本阶段只产出 `MemoryCandidate` 与 `AdmissionDecision`，不写 `memory_record` / `user_preference` / `AUDIT`。
- 候选的服务端字段（`candidateId`、`originTaskId`、`originConversationId`、`ownerKey`、`observedAt`）由提取器统一补齐；调用方自报的 `ownerKey` 不得覆盖服务端解析结果。
- 阈值全部来自 `PromotionProperties`；规则语义不得被配置绕过。
- 空输入/空候选不抛异常：提取返回空列表，裁决返回 `REJECT`。
- 本阶段不接 `TaskMemoryCoordinator` 与 Agent（Stage 6），不做调试 REST（Stage 7）。
- 注释与提交信息从简；提交信息用中文；每个 Task 一次提交。
- 只跑受影响的测试，不跑全量 `mvn test`。
- 工作目录：`D:\springcloud-demo\OrchestraResearch`；命令使用 Git Bash 语法。

## 本阶段不做

- 长期记忆写入、偏好写入、审计写入（Stage 5）。
- `TaskMemoryCoordinator` / Agent 接线、`ContextAssembler`（Stage 6）。
- 调试 REST 与演示接口（Stage 7）；六类场景用单测覆盖。
- 偏好 `ownerKey` 的 `userId` 解析：当前无 `userId` 入参，`GLOBAL` 偏好回退 `conversationId`（设计稿 §12 的 fallback 规则），Stage 6 传入 `userId` 后再切换。
- `PROJECT` 作用域：在 `projectId` 上下文就绪前一律拒绝（规则 8）。

## 后续阶段（不在本计划内）

| 阶段 | 交付物 | 依赖 |
|---|---|---|
| 5 | 长期记忆：`memory_record` 单表、`user_preference` 表、冲突裁决、审计、删除 | Stage 4 |
| 6 | 上下文装配与 Agent 接线：固定段顺序、偏好固定注入、记忆栅栏、`CHAT:*` 只读迁移 | Stage 2-5 |
| 7 | 调试 REST、演示接口与测试 | Stage 2-6 |

---

## Task 1: 设计稿实现约定与晋升配置

**Files:**
- Modify: `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/config/PromotionProperties.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`
- Modify: `src/main/resources/application.yaml`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/config/PromotionPropertiesTest.java`

**Interfaces:**
- Produces: `PromotionProperties` getters：`enabled=true`、`semanticMinConfidence=0.8`、`episodicMinConfidence=0.6`、`preferenceMinConfidence=0.9`。

- [x] **Step 1: 在设计稿 §6.5 补实现约定**

In `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`，在 §6.5 规则表之后、`被拒绝的候选写入 memory_record` 之前插入：

```text
实现约定（Stage 4）：
- `SOURCE_TRUST` 仅放行 `USER_EXPLICIT / USER_CONFIRMED / VERIFIED_TOOL / REPORT_ARTIFACT`；`MODEL_INFERENCE / CHITCHAT / LEGACY` 一律拒绝。
- `NO_CHITCHAT` 在来源为 `CHITCHAT` 或 `value/summary` 均为空时拒绝。
- `SCOPE_ALLOWED`：`PROJECT` 在 projectId 上下文就绪前一律拒绝；语义/情景提升到 `GLOBAL` 要求来源可信度不低于 `VERIFIED_TOOL`；偏好提升到 `GLOBAL` 仅接受 `USER_EXPLICIT`；`CONVERSATION` 要求 `ownerKey` 与当前会话一致。
```

- [x] **Step 2: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/config/PromotionPropertiesTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PromotionPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(PromotionProperties.class);
            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getSemanticMinConfidence()).isEqualTo(0.8);
            assertThat(props.getEpisodicMinConfidence()).isEqualTo(0.6);
            assertThat(props.getPreferenceMinConfidence()).isEqualTo(0.9);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.promotion.enabled=false",
                        "xtfcg.ai.memory.promotion.semantic-min-confidence=0.7",
                        "xtfcg.ai.memory.promotion.preference-min-confidence=0.95")
                .run(context -> {
                    var props = context.getBean(PromotionProperties.class);
                    assertThat(props.isEnabled()).isFalse();
                    assertThat(props.getSemanticMinConfidence()).isEqualTo(0.7);
                    assertThat(props.getPreferenceMinConfidence()).isEqualTo(0.95);
                });
    }
}
```

- [x] **Step 3: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=PromotionPropertiesTest test`

Expected: 编译失败，提示缺少 `PromotionProperties`。

- [x] **Step 4: 写配置类、注册 Bean、加 yaml**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/config/PromotionProperties.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

@Data
public class PromotionProperties {

    private boolean enabled = true;
    private double semanticMinConfidence = 0.8;
    private double episodicMinConfidence = 0.6;
    private double preferenceMinConfidence = 0.9;
}
```

In `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`，在 `sessionMemoryProperties()` 之后加：

```java
    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.promotion")
    public PromotionProperties promotionProperties() {
        return new PromotionProperties();
    }
```

In `src/main/resources/application.yaml`，在 `xtfcg.ai.memory.session` 块之后、`long-term:` 之前插入：

```yaml
      promotion:
        enabled: true                 # 任务结束后的记忆晋升总开关
        semantic-min-confidence: 0.8  # 语义记忆准入置信度
        episodic-min-confidence: 0.6  # 情景记忆准入置信度
        preference-min-confidence: 0.9 # 用户偏好准入置信度
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=PromotionPropertiesTest test`

Expected: PASS（2 个测试）。

- [x] **Step 6: 提交**

```bash
git add docs/superpowers/specs/2026-10-18-memory-architecture-design.md src/main/java/com/xtfcg/orchestraresearch/memory/config/PromotionProperties.java src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java src/main/resources/application.yaml src/test/java/com/xtfcg/orchestraresearch/memory/config/PromotionPropertiesTest.java
git commit -m "feat(memory): 新增晋升配置与规则约定"
```

---

## Task 2: 准入规则实现

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/AdmissionRuleIds.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/AdmissionService.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultAdmissionService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultAdmissionServiceTest.java`

**Interfaces:**
- Produces:
  - `AdmissionRuleIds.EVIDENCE_REQUIRED / KEY_REQUIRED / SOURCE_TRUST / PREFERENCE_CONSENT / CONFIDENCE_THRESHOLD / NOT_TEMPORARY / NO_CHITCHAT / SCOPE_ALLOWED`，`ALL` 为固定顺序列表。
  - `AdmissionService.evaluate(MemoryCandidate candidate, SessionState session): AdmissionDecision`
- Consumes: `MemoryCandidate`、`AdmissionDecision`、`SessionState`、`MemorySource.rank()`、`PromotionProperties`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultAdmissionServiceTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultAdmissionServiceTest {

    private PromotionProperties props;
    private DefaultAdmissionService service;

    @BeforeEach
    void setUp() {
        props = new PromotionProperties();
        service = new DefaultAdmissionService(props);
    }

    private static SessionState session() {
        return SessionState.builder().conversationId("conv-1").build();
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("依据")
                .observedAt(1L)
                .build();
    }

    private static MemoryCandidate candidate(MemoryType type, MemorySource source, String memoryKey,
                                             double confidence, boolean temporary) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(type)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey(memoryKey)
                .value("值")
                .summary("摘要")
                .confidence(confidence)
                .source(source)
                .evidence(List.of(evidence()))
                .temporary(temporary)
                .observedAt(1L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static List<String> failedRuleIds(AdmissionDecision decision) {
        return decision.getRuleResults().stream()
                .filter(rule -> !rule.isPassed())
                .map(AdmissionDecision.RuleResult::getRuleId)
                .toList();
    }

    @Test
    void acceptsExplicitPreferenceWithEvidence() {
        var decision = service.evaluate(
                candidate(MemoryType.PREFERENCE, MemorySource.USER_EXPLICIT, "report.language", 0.95, false),
                session());

        assertThat(decision.isAccepted()).isTrue();
        assertThat(decision.getOutcome()).isEqualTo(AdmissionOutcome.ACCEPT);
        assertThat(decision.getReason()).isEqualTo("全部规则通过");
        assertThat(decision.getRuleResults()).extracting(AdmissionDecision.RuleResult::getRuleId)
                .containsExactlyElementsOf(AdmissionRuleIds.ALL);
    }

    @Test
    void acceptsToolVerifiedSemanticFact() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, "market.size", 0.9, false),
                session());

        assertThat(decision.isAccepted()).isTrue();
    }

    @Test
    void rejectsMissingEvidence() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .memoryKey("market.size").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of()).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.EVIDENCE_REQUIRED);
    }

    @Test
    void rejectsSemanticWithoutKey() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, " ", 0.9, false),
                session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.KEY_REQUIRED);
    }

    @Test
    void rejectsEpisodicWithoutOriginTask() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.EPISODIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .summary("摘要").confidence(0.9).source(MemorySource.REPORT_ARTIFACT)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId(null).originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.KEY_REQUIRED);
    }

    @Test
    void rejectsModelInferenceAndChitchatSources() {
        var guess = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.MODEL_INFERENCE, "k", 0.9, false),
                session());
        var chitchat = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.CHITCHAT, "k", 0.9, false),
                session());

        assertThat(failedRuleIds(guess)).contains(AdmissionRuleIds.SOURCE_TRUST);
        assertThat(failedRuleIds(chitchat)).contains(AdmissionRuleIds.SOURCE_TRUST);
    }

    @Test
    void rejectsLegacySource() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.LEGACY, "k", 0.9, false),
                session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.SOURCE_TRUST);
    }

    @Test
    void rejectsPreferenceFromNonExplicitSource() {
        var decision = service.evaluate(
                candidate(MemoryType.PREFERENCE, MemorySource.USER_CONFIRMED, "report.language", 0.95, false),
                session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.PREFERENCE_CONSENT);
    }

    @Test
    void rejectsLowConfidenceByType() {
        var semantic = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, "k", 0.79, false), session());
        var episodic = service.evaluate(
                candidate(MemoryType.EPISODIC, MemorySource.REPORT_ARTIFACT, null, 0.59, false), session());
        var preference = service.evaluate(
                candidate(MemoryType.PREFERENCE, MemorySource.USER_EXPLICIT, "k", 0.89, false), session());

        assertThat(failedRuleIds(semantic)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
        assertThat(failedRuleIds(episodic)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
        assertThat(failedRuleIds(preference)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
    }

    @Test
    void rejectsOutOfRangeConfidence() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.VERIFIED_TOOL, "k", 1.2, false), session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.CONFIDENCE_THRESHOLD);
    }

    @Test
    void rejectsTemporaryCandidate() {
        var decision = service.evaluate(
                candidate(MemoryType.SEMANTIC, MemorySource.USER_EXPLICIT, "k", 0.95, true), session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.NOT_TEMPORARY);
    }

    @Test
    void rejectsBlankContent() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .memoryKey("k").value(" ").summary(null)
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.NO_CHITCHAT);
    }

    @Test
    void rejectsProjectScopeUntilSupported() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.PROJECT).ownerKey("conv-1")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.SCOPE_ALLOWED);
        assertThat(decision.getRuleResults().stream()
                .filter(r -> AdmissionRuleIds.SCOPE_ALLOWED.equals(r.getRuleId()))
                .findFirst().orElseThrow().getReason()).contains("PROJECT");
    }

    @Test
    void conversationScopeRequiresMatchingOwner() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("other-conv")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(failedRuleIds(decision)).contains(AdmissionRuleIds.SCOPE_ALLOWED);
    }

    @Test
    void globalSemanticRequiresTrustedSource() {
        var weak = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.GLOBAL).ownerKey("global")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.REPORT_ARTIFACT)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();
        var strong = MemoryCandidate.builder()
                .candidateId("cand-2").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.GLOBAL).ownerKey("global")
                .memoryKey("k").value("值").summary("摘要")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        assertThat(failedRuleIds(service.evaluate(weak, session())))
                .contains(AdmissionRuleIds.SCOPE_ALLOWED);
        assertThat(service.evaluate(strong, session()).isAccepted()).isTrue();
    }

    @Test
    void globalPreferenceOnlyForExplicitUser() {
        var explicit = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL).ownerKey("user-1")
                .memoryKey("report.language").value("中文").summary("报告默认中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence())).temporary(false).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        assertThat(service.evaluate(explicit, session()).isAccepted()).isTrue();
    }

    @Test
    void nullCandidateIsRejected() {
        var decision = service.evaluate(null, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(decision.getOutcome()).isEqualTo(AdmissionOutcome.REJECT);
        assertThat(decision.getRuleResults()).isEmpty();
    }

    @Test
    void allRulesRunEvenWhenEarlierFail() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1").type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION).ownerKey("conv-1")
                .memoryKey(null).value("值").summary("摘要")
                .confidence(0.2).source(MemorySource.MODEL_INFERENCE)
                .evidence(List.of()).temporary(true).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1")
                .build();

        var decision = service.evaluate(candidate, session());

        assertThat(decision.getRuleResults()).hasSize(AdmissionRuleIds.ALL.size());
        assertThat(decision.getRuleResults()).extracting(AdmissionDecision.RuleResult::getRuleId)
                .containsExactlyElementsOf(AdmissionRuleIds.ALL);
        assertThat(decision.isAccepted()).isFalse();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultAdmissionServiceTest test`

Expected: 编译失败，提示缺少 `DefaultAdmissionService` / `AdmissionRuleIds`。

- [x] **Step 3: 写规则 ID 常量**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/AdmissionRuleIds.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import java.util.List;

/**
 * 准入规则 ID：顺序固定，与设计稿 §6.5 一致。
 */
public final class AdmissionRuleIds {

    public static final String EVIDENCE_REQUIRED = "EVIDENCE_REQUIRED";
    public static final String KEY_REQUIRED = "KEY_REQUIRED";
    public static final String SOURCE_TRUST = "SOURCE_TRUST";
    public static final String PREFERENCE_CONSENT = "PREFERENCE_CONSENT";
    public static final String CONFIDENCE_THRESHOLD = "CONFIDENCE_THRESHOLD";
    public static final String NOT_TEMPORARY = "NOT_TEMPORARY";
    public static final String NO_CHITCHAT = "NO_CHITCHAT";
    public static final String SCOPE_ALLOWED = "SCOPE_ALLOWED";

    public static final List<String> ALL = List.of(
            EVIDENCE_REQUIRED,
            KEY_REQUIRED,
            SOURCE_TRUST,
            PREFERENCE_CONSENT,
            CONFIDENCE_THRESHOLD,
            NOT_TEMPORARY,
            NO_CHITCHAT,
            SCOPE_ALLOWED);

    private AdmissionRuleIds() {
    }
}
```

- [x] **Step 4: 写接口与默认实现**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/AdmissionService.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.SessionState;

/**
 * 准入裁决：纯规则、确定性，不调用 LLM。
 */
public interface AdmissionService {

    AdmissionDecision evaluate(MemoryCandidate candidate, SessionState session);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultAdmissionService.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 默认准入裁决：8 条规则全部执行，全部通过才接受。
 */
@Service
public class DefaultAdmissionService implements AdmissionService {

    private final PromotionProperties props;

    public DefaultAdmissionService(PromotionProperties props) {
        this.props = props;
    }

    @Override
    public AdmissionDecision evaluate(MemoryCandidate candidate, SessionState session) {
        if (candidate == null) {
            return AdmissionDecision.builder()
                    .accepted(false)
                    .outcome(AdmissionOutcome.REJECT)
                    .ruleResults(List.of())
                    .reason("候选为空")
                    .decidedAt(System.currentTimeMillis())
                    .build();
        }
        var safeSession = session == null ? new SessionState() : session;
        var results = List.of(
                evidenceRequired(candidate),
                keyRequired(candidate),
                sourceTrust(candidate),
                preferenceConsent(candidate),
                confidenceThreshold(candidate),
                notTemporary(candidate),
                noChitchat(candidate),
                scopeAllowed(candidate, safeSession));

        var accepted = results.stream().allMatch(AdmissionDecision.RuleResult::isPassed);
        var reason = accepted ? "全部规则通过" : results.stream()
                .filter(rule -> !rule.isPassed())
                .map(rule -> rule.getRuleId() + ": " + rule.getReason())
                .collect(Collectors.joining("；"));
        return AdmissionDecision.builder()
                .candidateId(candidate.getCandidateId())
                .accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .ruleResults(results)
                .reason(reason)
                .decidedAt(System.currentTimeMillis())
                .build();
    }

    private static AdmissionDecision.RuleResult evidenceRequired(MemoryCandidate candidate) {
        var hasEvidence = candidate.getEvidence() != null && candidate.getEvidence().stream()
                .anyMatch(evidence -> evidence != null && StrUtil.isNotBlank(evidence.getRef()));
        return hasEvidence
                ? pass(AdmissionRuleIds.EVIDENCE_REQUIRED, "存在有效证据引用")
                : fail(AdmissionRuleIds.EVIDENCE_REQUIRED, "缺少有效证据引用");
    }

    private static AdmissionDecision.RuleResult keyRequired(MemoryCandidate candidate) {
        if (candidate.getType() == null) {
            return fail(AdmissionRuleIds.KEY_REQUIRED, "记忆类型为空");
        }
        return switch (candidate.getType()) {
            case SEMANTIC, PREFERENCE -> StrUtil.isNotBlank(candidate.getMemoryKey())
                    ? pass(AdmissionRuleIds.KEY_REQUIRED, "memoryKey 存在")
                    : fail(AdmissionRuleIds.KEY_REQUIRED, "语义/偏好候选缺少 memoryKey");
            case EPISODIC -> StrUtil.isNotBlank(candidate.getOriginTaskId())
                    ? pass(AdmissionRuleIds.KEY_REQUIRED, "originTaskId 存在")
                    : fail(AdmissionRuleIds.KEY_REQUIRED, "情景候选缺少 originTaskId");
        };
    }

    private static AdmissionDecision.RuleResult sourceTrust(MemoryCandidate candidate) {
        if (candidate.getSource() == null) {
            return fail(AdmissionRuleIds.SOURCE_TRUST, "来源为空");
        }
        var allowed = switch (candidate.getSource()) {
            case USER_EXPLICIT, USER_CONFIRMED, VERIFIED_TOOL, REPORT_ARTIFACT -> true;
            case MODEL_INFERENCE, CHITCHAT, LEGACY -> false;
        };
        return allowed
                ? pass(AdmissionRuleIds.SOURCE_TRUST, "来源可信")
                : fail(AdmissionRuleIds.SOURCE_TRUST, "来源不可信: " + candidate.getSource());
    }

    private static AdmissionDecision.RuleResult preferenceConsent(MemoryCandidate candidate) {
        if (candidate.getType() != MemoryType.PREFERENCE) {
            return pass(AdmissionRuleIds.PREFERENCE_CONSENT, "非偏好候选");
        }
        return candidate.getSource() == MemorySource.USER_EXPLICIT
                ? pass(AdmissionRuleIds.PREFERENCE_CONSENT, "用户明确表达")
                : fail(AdmissionRuleIds.PREFERENCE_CONSENT, "偏好只接受 USER_EXPLICIT");
    }

    private AdmissionDecision.RuleResult confidenceThreshold(MemoryCandidate candidate) {
        if (candidate.getType() == null) {
            return fail(AdmissionRuleIds.CONFIDENCE_THRESHOLD, "记忆类型为空");
        }
        var min = switch (candidate.getType()) {
            case SEMANTIC -> props.getSemanticMinConfidence();
            case EPISODIC -> props.getEpisodicMinConfidence();
            case PREFERENCE -> props.getPreferenceMinConfidence();
        };
        var confidence = candidate.getConfidence();
        if (Double.isNaN(confidence) || confidence < 0 || confidence > 1) {
            return fail(AdmissionRuleIds.CONFIDENCE_THRESHOLD, "置信度越界: " + confidence);
        }
        return confidence >= min
                ? pass(AdmissionRuleIds.CONFIDENCE_THRESHOLD, "置信度达标")
                : fail(AdmissionRuleIds.CONFIDENCE_THRESHOLD,
                        "置信度 " + confidence + " 低于阈值 " + min);
    }

    private static AdmissionDecision.RuleResult notTemporary(MemoryCandidate candidate) {
        return candidate.isTemporary()
                ? fail(AdmissionRuleIds.NOT_TEMPORARY, "临时/一次性内容不晋升")
                : pass(AdmissionRuleIds.NOT_TEMPORARY, "非临时内容");
    }

    private static AdmissionDecision.RuleResult noChitchat(MemoryCandidate candidate) {
        if (candidate.getSource() == MemorySource.CHITCHAT) {
            return fail(AdmissionRuleIds.NO_CHITCHAT, "寒暄内容不晋升");
        }
        if (StrUtil.isBlank(candidate.getValue()) && StrUtil.isBlank(candidate.getSummary())) {
            return fail(AdmissionRuleIds.NO_CHITCHAT, "无信息量内容");
        }
        return pass(AdmissionRuleIds.NO_CHITCHAT, "有信息量");
    }

    private static AdmissionDecision.RuleResult scopeAllowed(MemoryCandidate candidate, SessionState session) {
        if (candidate.getScope() == null) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "作用域为空");
        }
        if (candidate.getType() == null) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "记忆类型为空");
        }
        return switch (candidate.getScope()) {
            case PROJECT -> fail(AdmissionRuleIds.SCOPE_ALLOWED, "PROJECT 作用域暂未支持");
            case CONVERSATION -> conversationScope(candidate, session);
            case GLOBAL -> globalScope(candidate);
        };
    }

    private static AdmissionDecision.RuleResult conversationScope(MemoryCandidate candidate,
                                                                   SessionState session) {
        if (StrUtil.isBlank(candidate.getOwnerKey())) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "会话作用域缺少 ownerKey");
        }
        if (StrUtil.isNotBlank(session.getConversationId())
                && !session.getConversationId().equals(candidate.getOwnerKey())) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "ownerKey 与当前会话不一致");
        }
        return pass(AdmissionRuleIds.SCOPE_ALLOWED, "会话作用域合法");
    }

    private static AdmissionDecision.RuleResult globalScope(MemoryCandidate candidate) {
        if (candidate.getType() == MemoryType.PREFERENCE) {
            return candidate.getSource() == MemorySource.USER_EXPLICIT
                    ? pass(AdmissionRuleIds.SCOPE_ALLOWED, "用户明确偏好可全局生效")
                    : fail(AdmissionRuleIds.SCOPE_ALLOWED, "全局偏好只接受 USER_EXPLICIT");
        }
        var rank = candidate.getSource() == null ? 0 : candidate.getSource().rank();
        return rank >= MemorySource.VERIFIED_TOOL.rank()
                ? pass(AdmissionRuleIds.SCOPE_ALLOWED, "证据等级允许全局")
                : fail(AdmissionRuleIds.SCOPE_ALLOWED, "证据等级不足，不能提升到全局");
    }

    private static AdmissionDecision.RuleResult pass(String ruleId, String reason) {
        return AdmissionDecision.RuleResult.builder()
                .ruleId(ruleId).passed(true).reason(reason).build();
    }

    private static AdmissionDecision.RuleResult fail(String ruleId, String reason) {
        return AdmissionDecision.RuleResult.builder()
                .ruleId(ruleId).passed(false).reason(reason).build();
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=DefaultAdmissionServiceTest test`

Expected: PASS（18 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/promotion/AdmissionRuleIds.java src/main/java/com/xtfcg/orchestraresearch/memory/promotion/AdmissionService.java src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultAdmissionService.java src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultAdmissionServiceTest.java
git commit -m "feat(memory): 实现晋升准入规则"
```

---

## Task 3: 候选提取器

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/MemoryCandidateExtractor.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultMemoryCandidateExtractor.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultMemoryCandidateExtractorTest.java`

**Interfaces:**
- Produces: `MemoryCandidateExtractor.extract(TaskOutcome outcome, TaskState taskState, SessionState session): List<MemoryCandidate>`
- Consumes: `TaskOutcome`、`TaskState`、`SessionState`、`MemoryCandidate`、`MemorySource`。

**提取规则：**
- 模型候选：原样复制并补齐服务端字段。
- `TaskState.facts`：每条非空文本的 fact → `SEMANTIC`，`memoryKey=fact.key`，`scope=CONVERSATION`。
- 任务结果：`finalResult` 非空 → 一条 `EPISODIC`，`summary=finalResult`，`source=REPORT_ARTIFACT`，`confidence=1.0`；证据优先取 `outcome.artifactRefs`，为空时合成一条 `REPORT` 证据（ref=taskId）。
- `SessionState.activeConstraints`：仅 `source=USER_EXPLICIT` 且文本非空 → `PREFERENCE`，`memoryKey="constraint:{id或索引}"`，`confidence=1.0`，`temporary` 沿用约束值。
- `ownerKey` 服务端解析：`CONVERSATION → conversationId`；`GLOBAL` 语义/情景 → `"global"`；`GLOBAL` 偏好 → `conversationId`（无则 `"default-owner"`）；`PROJECT` 保留原值（由规则 8 拒绝）。
- 不覆盖调用方传入的 `ownerKey`：提取器重新计算，模型自报值一律忽略。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultMemoryCandidateExtractorTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultMemoryCandidateExtractorTest {

    private DefaultMemoryCandidateExtractor extractor;

    @BeforeEach
    void setUp() {
        extractor = new DefaultMemoryCandidateExtractor();
    }

    private static TaskState taskState(String taskId, String conversationId) {
        return TaskState.builder()
                .identity(TaskIdentity.builder()
                        .conversationId(conversationId).taskId(taskId).build())
                .goal("调研新能源汽车")
                .build();
    }

    private static SessionState session() {
        return SessionState.builder()
                .conversationId("conv-1")
                .lastTaskId("task-1")
                .build();
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("依据").observedAt(1L).build();
    }

    @Test
    void extractsAndNormalizesModelCandidates() {
        var original = MemoryCandidate.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("attacker")
                .memoryKey("market.size")
                .value("增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence()))
                .temporary(false)
                .build();
        var outcome = TaskOutcome.builder().modelCandidates(List.of(original)).build();

        var result = extractor.extract(outcome, taskState("task-1", "conv-1"), session());

        assertThat(result).hasSize(1);
        var candidate = result.get(0);
        assertThat(candidate.getCandidateId()).isEqualTo("task-1:model:0");
        assertThat(candidate.getOriginTaskId()).isEqualTo("task-1");
        assertThat(candidate.getOriginConversationId()).isEqualTo("conv-1");
        assertThat(candidate.getOwnerKey()).isEqualTo("conv-1");
        assertThat(candidate.getObservedAt()).isPositive();
        assertThat(original.getCandidateId()).isNull();
        assertThat(original.getOwnerKey()).isEqualTo("attacker");
    }

    @Test
    void extractsSemanticCandidatesFromFacts() {
        var fact = TaskState.Fact.builder()
                .key("market.size")
                .text("2026 年销量增长 30%")
                .evidenceRefs(List.of(evidence()))
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .observedAt(2L)
                .build();
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .goal("调研")
                .facts(List.of(fact))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(), task, session());

        assertThat(result).hasSize(1);
        var candidate = result.get(0);
        assertThat(candidate.getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(candidate.getMemoryKey()).isEqualTo("market.size");
        assertThat(candidate.getValue()).isEqualTo("2026 年销量增长 30%");
        assertThat(candidate.getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
        assertThat(candidate.getCandidateId()).isEqualTo("task-1:fact:0");
        assertThat(candidate.getScope()).isEqualTo(MemoryScope.CONVERSATION);
        assertThat(candidate.getOwnerKey()).isEqualTo("conv-1");
    }

    @Test
    void extractsEpisodicCandidateFromResult() {
        var artifact = EvidenceRef.builder()
                .kind(EvidenceKind.REPORT).ref("artifact://r1").observedAt(3L).build();
        var outcome = TaskOutcome.builder()
                .finalResult("报告正文")
                .artifactRefs(List.of(artifact))
                .build();

        var result = extractor.extract(outcome, taskState("task-1", "conv-1"), session());

        assertThat(result).hasSize(1);
        var candidate = result.get(0);
        assertThat(candidate.getType()).isEqualTo(MemoryType.EPISODIC);
        assertThat(candidate.getSummary()).isEqualTo("报告正文");
        assertThat(candidate.getOriginTaskId()).isEqualTo("task-1");
        assertThat(candidate.getEvidence()).containsExactly(artifact);
        assertThat(candidate.getCandidateId()).isEqualTo("task-1:episode:0");
        assertThat(candidate.getConfidence()).isEqualTo(1.0);
        assertThat(candidate.getSource()).isEqualTo(MemorySource.REPORT_ARTIFACT);
    }

    @Test
    void episodicFallsBackToReportEvidenceWhenNoArtifacts() {
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .goal("调研新能源汽车")
                .build();

        var result = extractor.extract(
                TaskOutcome.builder().finalResult("报告正文").build(), task, session());

        assertThat(result).hasSize(1);
        var evidence = result.get(0).getEvidence().get(0);
        assertThat(evidence.getKind()).isEqualTo(EvidenceKind.REPORT);
        assertThat(evidence.getRef()).isEqualTo("task-1");
    }

    @Test
    void extractsPreferenceCandidatesFromExplicitConstraints() {
        var normal = TaskState.Constraint.builder()
                .id("c1").text("以后报告都用中文")
                .source(MemorySource.USER_EXPLICIT)
                .evidenceRefs(List.of(evidence()))
                .temporary(false).observedAt(4L)
                .build();
        var temporary = TaskState.Constraint.builder()
                .id("c2").text("这次用英文")
                .source(MemorySource.USER_EXPLICIT)
                .evidenceRefs(List.of(evidence()))
                .temporary(true).observedAt(5L)
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .lastTaskId("task-1")
                .activeConstraints(List.of(normal, temporary))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(),
                taskState("task-1", "conv-1"), session);

        assertThat(result).hasSize(2);
        assertThat(result).allSatisfy(candidate -> {
            assertThat(candidate.getType()).isEqualTo(MemoryType.PREFERENCE);
            assertThat(candidate.getSource()).isEqualTo(MemorySource.USER_EXPLICIT);
            assertThat(candidate.getMemoryKey()).startsWith("constraint:");
            assertThat(candidate.getConfidence()).isEqualTo(1.0);
        });
        assertThat(result.get(0).isTemporary()).isFalse();
        assertThat(result.get(1).isTemporary()).isTrue();
    }

    @Test
    void skipsNonExplicitConstraints() {
        var inferred = TaskState.Constraint.builder()
                .id("c1").text("用中文")
                .source(MemorySource.MODEL_INFERENCE)
                .temporary(false).observedAt(1L)
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .activeConstraints(List.of(inferred))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(),
                taskState("task-1", "conv-1"), session);

        assertThat(result).isEmpty();
    }

    @Test
    void usesSessionFallbacksWhenIdentityMissing() {
        var task = TaskState.builder().goal("调研").build();
        var session = SessionState.builder()
                .conversationId("conv-9")
                .lastTaskId("task-9")
                .build();
        var modelCandidate = MemoryCandidate.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .memoryKey("k").value("v").summary("v")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false)
                .build();

        var result = extractor.extract(
                TaskOutcome.builder().modelCandidates(List.of(modelCandidate)).build(), task, session);

        assertThat(result.get(0).getOriginTaskId()).isEqualTo("task-9");
        assertThat(result.get(0).getOriginConversationId()).isEqualTo("conv-9");
        assertThat(result.get(0).getOwnerKey()).isEqualTo("conv-9");
    }

    @Test
    void resolvesGlobalOwnerKeysServerSide() {
        var preference = MemoryCandidate.builder()
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("attacker")
                .memoryKey("report.language").value("中文").summary("中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence())).temporary(false)
                .build();
        var semantic = MemoryCandidate.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("attacker")
                .memoryKey("k").value("v").summary("v")
                .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence())).temporary(false)
                .build();

        var result = extractor.extract(
                TaskOutcome.builder().modelCandidates(List.of(preference, semantic)).build(),
                taskState("task-1", "conv-1"), session());

        assertThat(result.get(0).getOwnerKey()).isEqualTo("conv-1");
        assertThat(result.get(1).getOwnerKey()).isEqualTo("global");
    }

    @Test
    void skipsBlankFactsAndConstraints() {
        var blankFact = TaskState.Fact.builder().key("k").text(" ").confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL).build();
        var blankConstraint = TaskState.Constraint.builder().id("c1").text(" ")
                .source(MemorySource.USER_EXPLICIT).build();
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .facts(List.of(blankFact))
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .activeConstraints(List.of(blankConstraint))
                .build();

        var result = extractor.extract(TaskOutcome.builder().build(), task, session);

        assertThat(result).isEmpty();
    }

    @Test
    void nullInputsProduceEmptyList() {
        assertThat(extractor.extract(null, null, null)).isEmpty();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultMemoryCandidateExtractorTest test`

Expected: 编译失败，提示缺少 `DefaultMemoryCandidateExtractor`。

- [x] **Step 3: 写接口与实现**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/MemoryCandidateExtractor.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;

import java.util.List;

/**
 * 晋升候选提取：规则提取 + 模型候选，统一补齐服务端字段。
 */
public interface MemoryCandidateExtractor {

    List<MemoryCandidate> extract(TaskOutcome outcome, TaskState taskState, SessionState session);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultMemoryCandidateExtractor.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 默认候选提取：facts → 语义；任务结果 → 情景；用户明确约束 → 偏好；模型候选原样接管。
 */
@Component
public class DefaultMemoryCandidateExtractor implements MemoryCandidateExtractor {

    @Override
    public List<MemoryCandidate> extract(TaskOutcome outcome, TaskState taskState, SessionState session) {
        var safeOutcome = outcome == null ? new TaskOutcome() : outcome;
        var safeTask = taskState == null ? new TaskState() : taskState;
        var safeSession = session == null ? new SessionState() : session;
        var identity = safeTask.getIdentity();
        var taskId = identity != null && StrUtil.isNotBlank(identity.getTaskId())
                ? identity.getTaskId() : safeSession.getLastTaskId();
        var conversationId = identity != null && StrUtil.isNotBlank(identity.getConversationId())
                ? identity.getConversationId() : safeSession.getConversationId();
        var now = System.currentTimeMillis();
        var result = new ArrayList<MemoryCandidate>();

        var modelCandidates = safe(safeOutcome.getModelCandidates());
        for (int i = 0; i < modelCandidates.size(); i++) {
            var candidate = modelCandidates.get(i);
            if (candidate != null) {
                result.add(normalize(candidate, taskId, conversationId, "model", i, now));
            }
        }

        var factIndex = 0;
        for (var fact : safe(safeTask.getFacts())) {
            if (fact == null || StrUtil.isBlank(fact.getText())) {
                continue;
            }
            result.add(normalize(MemoryCandidate.builder()
                    .candidateId(candidateId(taskId, "fact", factIndex))
                    .type(MemoryType.SEMANTIC)
                    .scope(MemoryScope.CONVERSATION)
                    .memoryKey(fact.getKey())
                    .value(fact.getText())
                    .summary(fact.getText())
                    .confidence(fact.getConfidence())
                    .source(fact.getSource())
                    .evidence(new ArrayList<>(safe(fact.getEvidenceRefs())))
                    .temporary(false)
                    .observedAt(fact.getObservedAt())
                    .build(), taskId, conversationId, "fact", factIndex, now));
            factIndex++;
        }

        if (StrUtil.isNotBlank(safeOutcome.getFinalResult())) {
            result.add(episodic(safeOutcome, safeTask, taskId, conversationId, now));
        }

        var constraintIndex = 0;
        for (var constraint : safe(safeSession.getActiveConstraints())) {
            if (constraint == null || StrUtil.isBlank(constraint.getText())
                    || constraint.getSource() != MemorySource.USER_EXPLICIT) {
                continue;
            }
            result.add(normalize(MemoryCandidate.builder()
                    .candidateId(candidateId(taskId, "constraint", constraintIndex))
                    .type(MemoryType.PREFERENCE)
                    .scope(MemoryScope.CONVERSATION)
                    .memoryKey(constraintKey(constraint, constraintIndex))
                    .value(constraint.getText())
                    .summary(constraint.getText())
                    .confidence(1.0)
                    .source(MemorySource.USER_EXPLICIT)
                    .evidence(new ArrayList<>(safe(constraint.getEvidenceRefs())))
                    .temporary(constraint.isTemporary())
                    .observedAt(constraint.getObservedAt())
                    .build(), taskId, conversationId, "constraint", constraintIndex, now));
            constraintIndex++;
        }
        return result;
    }

    private static MemoryCandidate episodic(TaskOutcome outcome, TaskState taskState,
                                            String taskId, String conversationId, long now) {
        var evidence = new ArrayList<>(safe(outcome.getArtifactRefs()));
        if (evidence.isEmpty()) {
            evidence.add(EvidenceRef.builder()
                    .kind(EvidenceKind.REPORT)
                    .ref(StrUtil.blankToDefault(taskId, "task"))
                    .quote(StrUtil.maxLength(StrUtil.nullToEmpty(taskState.getGoal()), 200))
                    .observedAt(now)
                    .build());
        }
        return normalize(MemoryCandidate.builder()
                .candidateId(candidateId(taskId, "episode", 0))
                .type(MemoryType.EPISODIC)
                .scope(MemoryScope.CONVERSATION)
                .memoryKey(null)
                .value(null)
                .summary(outcome.getFinalResult())
                .confidence(1.0)
                .source(MemorySource.REPORT_ARTIFACT)
                .evidence(evidence)
                .temporary(false)
                .observedAt(now)
                .build(), taskId, conversationId, "episode", 0, now);
    }

    private static MemoryCandidate normalize(MemoryCandidate source, String taskId, String conversationId,
                                             String prefix, int index, long now) {
        return MemoryCandidate.builder()
                .candidateId(StrUtil.blankToDefault(source.getCandidateId(),
                        candidateId(taskId, prefix, index)))
                .type(source.getType())
                .scope(source.getScope())
                .ownerKey(resolveOwnerKey(source, conversationId))
                .memoryKey(source.getMemoryKey())
                .value(source.getValue())
                .summary(source.getSummary())
                .confidence(source.getConfidence())
                .source(source.getSource())
                .evidence(new ArrayList<>(safe(source.getEvidence())))
                .temporary(source.isTemporary())
                .observedAt(source.getObservedAt() > 0 ? source.getObservedAt() : now)
                .originTaskId(StrUtil.blankToDefault(source.getOriginTaskId(), taskId))
                .originConversationId(StrUtil.blankToDefault(
                        source.getOriginConversationId(), conversationId))
                .build();
    }

    private static String resolveOwnerKey(MemoryCandidate source, String conversationId) {
        if (source.getScope() == null) {
            return source.getOwnerKey();
        }
        return switch (source.getScope()) {
            case CONVERSATION -> conversationId;
            case GLOBAL -> source.getType() == MemoryType.PREFERENCE
                    ? StrUtil.blankToDefault(conversationId, "default-owner")
                    : "global";
            case PROJECT -> source.getOwnerKey();
        };
    }

    private static String constraintKey(TaskState.Constraint constraint, int index) {
        return "constraint:" + (StrUtil.isNotBlank(constraint.getId())
                ? constraint.getId() : String.valueOf(index));
    }

    private static String candidateId(String taskId, String prefix, int index) {
        return StrUtil.blankToDefault(taskId, "task") + ":" + prefix + ":" + index;
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=DefaultMemoryCandidateExtractorTest test`

Expected: PASS（10 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/promotion/MemoryCandidateExtractor.java src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultMemoryCandidateExtractor.java src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultMemoryCandidateExtractorTest.java
git commit -m "feat(memory): 实现晋升候选提取"
```

---

## Task 4: 晋升编排服务

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionResult.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionService.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultPromotionService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultPromotionServiceTest.java`

**Interfaces:**
- Produces:
  - `PromotionResult { items: List<PromotionItem>, acceptedCandidates(): List<MemoryCandidate>, decisions(): List<AdmissionDecision> }`
  - `PromotionResult.PromotionItem { candidate, decision }`
  - `PromotionService.promote(TaskOutcome outcome, TaskState taskState, SessionState session): PromotionResult`
- Consumes: `MemoryCandidateExtractor`、`AdmissionService`、`PromotionProperties`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultPromotionServiceTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultPromotionServiceTest {

    private MemoryCandidateExtractor extractor;
    private AdmissionService admissionService;
    private PromotionProperties props;
    private DefaultPromotionService service;

    @BeforeEach
    void setUp() {
        extractor = mock(MemoryCandidateExtractor.class);
        admissionService = mock(AdmissionService.class);
        props = new PromotionProperties();
        service = new DefaultPromotionService(extractor, admissionService, props);
    }

    private static MemoryCandidate candidate(String id) {
        return MemoryCandidate.builder().candidateId(id).build();
    }

    private static AdmissionDecision decision(String candidateId, boolean accepted) {
        return AdmissionDecision.builder()
                .candidateId(candidateId)
                .accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .ruleResults(List.of())
                .reason("测试")
                .decidedAt(1L)
                .build();
    }

    @Test
    void promoteCombinesExtractionAndAdmission() {
        var first = candidate("c1");
        var second = candidate("c2");
        var session = SessionState.builder().conversationId("conv-1").build();
        when(extractor.extract(any(), any(), any())).thenReturn(List.of(first, second));
        when(admissionService.evaluate(first, session)).thenReturn(decision("c1", true));
        when(admissionService.evaluate(second, session)).thenReturn(decision("c2", false));

        var result = service.promote(TaskOutcome.builder().build(), TaskState.builder().build(), session);

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.acceptedCandidates()).containsExactly(first);
        assertThat(result.decisions()).extracting(AdmissionDecision::getCandidateId)
                .containsExactly("c1", "c2");
    }

    @Test
    void promoteReturnsEmptyWhenDisabled() {
        props.setEnabled(false);

        var result = service.promote(TaskOutcome.builder().build(), TaskState.builder().build(),
                SessionState.builder().build());

        assertThat(result.getItems()).isEmpty();
        assertThat(result.acceptedCandidates()).isEmpty();
        verifyNoInteractions(extractor, admissionService);
    }

    @Test
    void promotePassesSessionToAdmission() {
        var candidate = candidate("c1");
        var session = SessionState.builder().conversationId("conv-1").build();
        when(extractor.extract(any(), any(), any())).thenReturn(List.of(candidate));
        when(admissionService.evaluate(candidate, session)).thenReturn(decision("c1", true));

        service.promote(TaskOutcome.builder().build(), TaskState.builder().build(), session);

        verify(admissionService).evaluate(candidate, session);
    }

    @Test
    void promoteSkipsNullCandidates() {
        when(extractor.extract(any(), any(), any()))
                .thenReturn(java.util.Arrays.asList(null, candidate("c1")));
        when(admissionService.evaluate(any(), any())).thenReturn(decision("c1", true));

        var result = service.promote(TaskOutcome.builder().build(), TaskState.builder().build(),
                SessionState.builder().build());

        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getCandidate().getCandidateId()).isEqualTo("c1");
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultPromotionServiceTest test`

Expected: 编译失败，提示缺少 `DefaultPromotionService` / `PromotionResult`。

- [x] **Step 3: 写 PromotionResult / 接口 / 实现**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionResult.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次晋升的完整结果：候选与裁决一一对应，accepted 供 Stage 5 写入。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PromotionResult {

    @Builder.Default
    private List<PromotionItem> items = new ArrayList<>();

    public List<MemoryCandidate> acceptedCandidates() {
        return items.stream()
                .filter(item -> item.getDecision() != null && item.getDecision().isAccepted())
                .map(PromotionItem::getCandidate)
                .toList();
    }

    public List<AdmissionDecision> decisions() {
        return items.stream().map(PromotionItem::getDecision).toList();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PromotionItem {
        private MemoryCandidate candidate;
        private AdmissionDecision decision;
    }
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionService.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;

/**
 * 晋升编排：提取候选并逐条裁决；只产出结果，不写长期存储。
 */
public interface PromotionService {

    PromotionResult promote(TaskOutcome outcome, TaskState taskState, SessionState session);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultPromotionService.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;

/**
 * 默认晋升编排：开关关闭时返回空结果，否则提取 + 逐条裁决。
 */
@Service
public class DefaultPromotionService implements PromotionService {

    private final MemoryCandidateExtractor extractor;
    private final AdmissionService admissionService;
    private final PromotionProperties props;

    public DefaultPromotionService(MemoryCandidateExtractor extractor,
                                   AdmissionService admissionService,
                                   PromotionProperties props) {
        this.extractor = extractor;
        this.admissionService = admissionService;
        this.props = props;
    }

    @Override
    public PromotionResult promote(TaskOutcome outcome, TaskState taskState, SessionState session) {
        if (!props.isEnabled()) {
            return PromotionResult.builder().build();
        }
        var items = new ArrayList<PromotionResult.PromotionItem>();
        for (var candidate : extractor.extract(outcome, taskState, session)) {
            if (candidate == null) {
                continue;
            }
            items.add(PromotionResult.PromotionItem.builder()
                    .candidate(candidate)
                    .decision(admissionService.evaluate(candidate, session))
                    .build());
        }
        return PromotionResult.builder().items(items).build();
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=DefaultPromotionServiceTest test`

Expected: PASS（4 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionResult.java src/main/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionService.java src/main/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultPromotionService.java src/test/java/com/xtfcg/orchestraresearch/memory/promotion/DefaultPromotionServiceTest.java
git commit -m "feat(memory): 实现晋升编排服务"
```

---

## Task 5: 六类演示场景验收测试

**Files:**
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionScenarioTest.java`

**Interfaces:**
- Consumes: `DefaultAdmissionService`（六类场景）、`DefaultMemoryCandidateExtractor` + `DefaultAdmissionService` + `DefaultPromotionService`（端到端）。

- [x] **Step 1: 写场景测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionScenarioTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.EvidenceKind;
import com.xtfcg.orchestraresearch.memory.api.EvidenceRef;
import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PromotionScenarioTest {

    private PromotionProperties props;
    private DefaultAdmissionService admission;
    private DefaultPromotionService promotionService;

    @BeforeEach
    void setUp() {
        props = new PromotionProperties();
        admission = new DefaultAdmissionService(props);
        promotionService = new DefaultPromotionService(
                new DefaultMemoryCandidateExtractor(), admission, props);
    }

    private static SessionState session() {
        return SessionState.builder().conversationId("conv-1").lastTaskId("task-1").build();
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("依据").observedAt(1L).build();
    }

    private static MemoryCandidate candidate(MemoryType type, MemorySource source, String memoryKey,
                                             String value, double confidence, boolean temporary) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(type)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey(memoryKey)
                .value(value)
                .summary(value)
                .confidence(confidence)
                .source(source)
                .evidence(List.of(evidence()))
                .temporary(temporary)
                .observedAt(1L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static List<String> failedRuleIds(AdmissionDecision decision) {
        return decision.getRuleResults().stream()
                .filter(rule -> !rule.isPassed())
                .map(AdmissionDecision.RuleResult::getRuleId)
                .toList();
    }

    @Test
    void explicitPreferenceIsAccepted() {
        var decision = admission.evaluate(candidate(MemoryType.PREFERENCE,
                MemorySource.USER_EXPLICIT, "report.language", "以后报告都用中文", 0.95, false), session());

        assertThat(decision.isAccepted()).isTrue();
    }

    @Test
    void toolVerifiedFactIsAccepted() {
        var decision = admission.evaluate(candidate(MemoryType.SEMANTIC,
                MemorySource.VERIFIED_TOOL, "market.size", "2026 年销量增长 30%", 0.9, false), session());

        assertThat(decision.isAccepted()).isTrue();
    }

    @Test
    void chitchatIsRejected() {
        var decision = admission.evaluate(candidate(MemoryType.SEMANTIC,
                MemorySource.CHITCHAT, "greeting", "你好", 0.9, false), session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision))
                .contains(AdmissionRuleIds.SOURCE_TRUST, AdmissionRuleIds.NO_CHITCHAT);
    }

    @Test
    void modelGuessWithoutEvidenceIsRejected() {
        var guess = MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("可能增长 50%")
                .summary("可能增长 50%")
                .confidence(0.9)
                .source(MemorySource.MODEL_INFERENCE)
                .evidence(List.of())
                .temporary(false)
                .observedAt(1L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();

        var decision = admission.evaluate(guess, session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision))
                .contains(AdmissionRuleIds.EVIDENCE_REQUIRED, AdmissionRuleIds.SOURCE_TRUST);
    }

    @Test
    void oneOffTemporaryRequestIsRejected() {
        var decision = admission.evaluate(candidate(MemoryType.SEMANTIC,
                MemorySource.USER_EXPLICIT, "report.count", "这次先给我 3 条", 0.95, true), session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).containsExactly(AdmissionRuleIds.NOT_TEMPORARY);
    }

    @Test
    void temporaryPreferenceIsRejected() {
        var decision = admission.evaluate(candidate(MemoryType.PREFERENCE,
                MemorySource.USER_EXPLICIT, "report.language", "这次用英文", 0.95, true), session());

        assertThat(decision.isAccepted()).isFalse();
        assertThat(failedRuleIds(decision)).containsExactly(AdmissionRuleIds.NOT_TEMPORARY);
    }

    @Test
    void endToEndPromotionAcceptsExtractedCandidates() {
        var task = TaskState.builder()
                .identity(TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build())
                .goal("调研新能源汽车")
                .facts(List.of(TaskState.Fact.builder()
                        .key("market.size").text("2026 年销量增长 30%")
                        .evidenceRefs(List.of(evidence()))
                        .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                        .observedAt(1L).build()))
                .build();
        var outcome = TaskOutcome.builder()
                .finalResult("研究报告正文")
                .artifactRefs(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.REPORT).ref("artifact://r1").observedAt(2L).build()))
                .build();
        var session = SessionState.builder()
                .conversationId("conv-1")
                .lastTaskId("task-1")
                .activeConstraints(List.of(TaskState.Constraint.builder()
                        .id("c1").text("以后报告都用中文")
                        .source(MemorySource.USER_EXPLICIT)
                        .evidenceRefs(List.of(evidence()))
                        .temporary(false).observedAt(3L).build()))
                .build();

        var result = promotionService.promote(outcome, task, session);

        assertThat(result.getItems()).hasSize(3);
        assertThat(result.acceptedCandidates()).hasSize(3);
    }
}
```

- [x] **Step 2: 运行测试**

Run: `mvn -q -Dtest=PromotionScenarioTest test`

Expected: PASS（7 个测试）。

- [x] **Step 3: 提交**

```bash
git add src/test/java/com/xtfcg/orchestraresearch/memory/promotion/PromotionScenarioTest.java
git commit -m "test(memory): 覆盖晋升六类演示场景"
```

---

## Final Verification

- [x] `mvn -q -DskipTests compile` → BUILD SUCCESS。
- [x] `mvn -q -Dtest=PromotionPropertiesTest,DefaultAdmissionServiceTest,DefaultMemoryCandidateExtractorTest,DefaultPromotionServiceTest,PromotionScenarioTest,MigrationCheckTest test` → 全部 PASS（含 Spring 上下文装配回归）。
- [x] `git status --short` → 只包含本阶段新增/修改文件，无意外改动。
- [x] 检查晋升包没有写长期存储：`grep -r "LongTermMemoryService\|PreferenceService\|memory_record\|user_preference\|AUDIT" src/main/java/com/xtfcg/orchestraresearch/memory/promotion` → 无匹配。
- [x] 检查规则顺序与设计稿 §6.5 一致：`AdmissionRuleIds.ALL` 顺序为 `EVIDENCE_REQUIRED → KEY_REQUIRED → SOURCE_TRUST → PREFERENCE_CONSENT → CONFIDENCE_THRESHOLD → NOT_TEMPORARY → NO_CHITCHAT → SCOPE_ALLOWED`。
- [x] 检查模型候选不会被提取器原地修改（单测已断言原始对象 `candidateId/ownerKey` 不变）。
- [x] 检查六类场景的结果：偏好接受、工具事实接受、寒暄拒绝、模型猜测拒绝、一次性要求拒绝、临时偏好拒绝。
