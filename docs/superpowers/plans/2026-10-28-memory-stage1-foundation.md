# 记忆模块 v2 第一阶段（memory.api + LlmProvider）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 建立记忆三层架构的 `memory.api` 契约与 DTO，并引入极薄的 `LlmProvider` 接缝。

**Architecture:** 本阶段只做契约层，不接 Agent、不接存储实现。所有 DTO 用 Lombok 数据类，时间戳统一用 epoch millis（与 `TaskCheckpoint` 一致），JSON 用 Hutool（与现有 Redis 记忆一致）。`LlmProvider` 只暴露两个 `ChatModel` 获取方法，默认实现直接返回 Spring 注入的 `mainAgentModel` / `planModel`；未来网关层替换实现即可，`AiConfig` 与 Agent 无需改动。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Lombok · Hutool JSON · JUnit 5 · Mockito · AssertJ

**执行状态：** Stage 1 已完成（2026-10-28），12 个定向测试全部通过；改动留在工作区未提交。

## Global Constraints

- Java 17；Spring Boot 3.5.14；Spring AI 1.1.2。
- DTO 统一使用 Lombok `@Data @Builder @NoArgsConstructor @AllArgsConstructor`。
- 所有时间戳字段使用 `long`（epoch millis），可空时间用 `Long`。
- `schemaVersion` 默认值统一为 `MemorySchemaVersion.CURRENT = "1"`。
- 本阶段不改变任何现有 Agent / 记忆行为；`LlmProvider` 默认实现只做转发。
- 记忆故障不阻断主任务：契约层不抛存储异常。
- 注释与提交信息只写核心解释（项目既有偏好）。
- 只跑受影响的测试，不跑全量 `mvn test`。
- 工作目录：`D:\springcloud-demo\OrchestraResearch`；命令使用 Git Bash 语法。

## 路线图（后续阶段，不在本计划内）

| 阶段 | 交付物 | 依赖 |
|---|---|---|
| 2 | 工作记忆：`GroupPartition` 存储、单写者校验、确定性 `merge`、`ResumeView`、实体合并 | 阶段 1 |
| 3 | 短期记忆：`SessionState` 存储、20 条原文窗口、滚动摘要并存、overflow 重试 | 阶段 1 |
| 4 | 晋升：候选提取、准入规则（含偏好）、六类演示场景 | 阶段 1、2、3 |
| 5 | 长期记忆：`memory_record` 单表、`user_preference` 表、冲突裁决、审计、删除 | 阶段 1、4 |
| 6 | 上下文装配与 Agent 接线：固定段顺序、偏好固定注入、记忆栅栏、每次调用重装配 | 阶段 2-5 |
| 7 | 调试 REST、演示接口与测试 | 阶段 2-6 |

每个后续阶段在开工前单独拆一份同格式的详细计划。

---

## Task 1: LlmProvider 接缝

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/LlmProvider.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/llm/DefaultLlmProvider.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/config/AiConfig.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/llm/DefaultLlmProviderTest.java`

**Interfaces:**
- Consumes: `ModelConfig.MAIN_AGENT`、`ModelConfig.PLAN_AGENT` bean 名称。
- Produces:
  - `LlmProvider.mainAgentModel(): ChatModel`
  - `LlmProvider.planModel(): ChatModel`
  - `DefaultLlmProvider(ChatModel mainAgentModel, ChatModel planModel)`

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/llm/DefaultLlmProviderTest.java`:

```java
package com.xtfcg.orchestraresearch.llm;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DefaultLlmProviderTest {

    @Test
    void returnsInjectedModels() {
        ChatModel main = mock(ChatModel.class);
        ChatModel plan = mock(ChatModel.class);

        LlmProvider provider = new DefaultLlmProvider(main, plan);

        assertThat(provider.mainAgentModel()).isSameAs(main);
        assertThat(provider.planModel()).isSameAs(plan);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultLlmProviderTest test`

Expected: 编译失败，提示找不到 `LlmProvider` / `DefaultLlmProvider`。

- [x] **Step 3: 实现接口与默认实现**

Create `src/main/java/com/xtfcg/orchestraresearch/llm/LlmProvider.java`:

```java
package com.xtfcg.orchestraresearch.llm;

import org.springframework.ai.chat.model.ChatModel;

/**
 * ChatModel 获取接缝：未来网关层只替换实现，AiConfig 与 Agent 不变。
 */
public interface LlmProvider {

    ChatModel mainAgentModel();

    ChatModel planModel();
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/llm/DefaultLlmProvider.java`:

```java
package com.xtfcg.orchestraresearch.llm;

import com.xtfcg.orchestraresearch.config.ModelConfig;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 默认实现：直接返回当前 Spring 注入的两个 ChatModel。
 */
@Component
public class DefaultLlmProvider implements LlmProvider {

    private final ChatModel mainAgentModel;
    private final ChatModel planModel;

    public DefaultLlmProvider(@Qualifier(ModelConfig.MAIN_AGENT) ChatModel mainAgentModel,
                              @Qualifier(ModelConfig.PLAN_AGENT) ChatModel planModel) {
        this.mainAgentModel = mainAgentModel;
        this.planModel = planModel;
    }

    @Override
    public ChatModel mainAgentModel() {
        return mainAgentModel;
    }

    @Override
    public ChatModel planModel() {
        return planModel;
    }
}
```

- [x] **Step 4: 让 AiConfig 通过 LlmProvider 获取 ChatModel**

In `src/main/java/com/xtfcg/orchestraresearch/config/AiConfig.java`:

- Remove imports `org.springframework.ai.chat.model.ChatModel` and `org.springframework.beans.factory.annotation.Qualifier`.
- Add import `com.xtfcg.orchestraresearch.llm.LlmProvider`.
- Replace the two `ChatClient` bean methods with:

```java
    @Bean
    public ChatClient chatClient(LlmProvider llmProvider, Advisor loggerAdvisor) {
        return ChatClient.builder(llmProvider.mainAgentModel())
                .defaultAdvisors(loggerAdvisor)
                .build();
    }

    @Bean(name = ModelConfig.PLAN_AGENT_CLIENT)
    public ChatClient planChatClient(LlmProvider llmProvider, Advisor loggerAdvisor) {
        return ChatClient.builder(llmProvider.planModel())
                .defaultAdvisors(loggerAdvisor)
                .build();
    }
```

Keep all other beans/methods unchanged.

- [x] **Step 5: 运行测试与编译**

Run: `mvn -q -Dtest=DefaultLlmProviderTest test`

Expected: PASS。

Run: `mvn -q -DskipTests compile`

Expected: BUILD SUCCESS。

Run: `mvn -q -Dtest=MigrationCheckTest test`

Expected: PASS（Spring 上下文能装配 `DefaultLlmProvider` 并创建 `PlannerNode`）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/llm src/test/java/com/xtfcg/orchestraresearch/llm src/main/java/com/xtfcg/orchestraresearch/config/AiConfig.java
git commit -m "feat(memory): add LlmProvider seam for ChatModel"
```

---

## Task 2: 共享枚举、schemaVersion、EvidenceRef

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySchemaVersion.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskStatus.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/PartitionStatus.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/PlanItemStatus.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TodoStatus.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MessageRole.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/EntityType.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryType.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryRecordType.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryScope.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySource.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryStatus.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/EvidenceKind.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/AuditAction.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/AdmissionOutcome.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextSection.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/EvidenceRef.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/EvidenceRefJsonTest.java`

**Interfaces:**
- Produces all enum types and `EvidenceRef` used by later tasks.
- `MemorySchemaVersion.CURRENT = "1"`.

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/EvidenceRefJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceRefJsonTest {

    @Test
    void jsonRoundTripPreservesEnumAndFields() {
        var original = EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("以后报告都用中文")
                .observedAt(1750000000000L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), EvidenceRef.class);

        assertThat(restored).isEqualTo(original);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=EvidenceRefJsonTest test`

Expected: 编译失败，提示找不到 `EvidenceRef` / `EvidenceKind`。

- [x] **Step 3: 写枚举与 schemaVersion**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySchemaVersion.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

public final class MemorySchemaVersion {

    public static final String CURRENT = "1";

    private MemorySchemaVersion() {
    }
}
```

Create the enums:

```java
// TaskStatus.java
package com.xtfcg.orchestraresearch.memory.api;

public enum TaskStatus {
    RUNNING, SUCCEEDED, FAILED, CANCELLED
}
```

```java
// PartitionStatus.java
package com.xtfcg.orchestraresearch.memory.api;

public enum PartitionStatus {
    RUNNING, COMPLETED, FAILED, CANCELLED
}
```

```java
// PlanItemStatus.java
package com.xtfcg.orchestraresearch.memory.api;

public enum PlanItemStatus {
    PENDING, RUNNING, DONE, FAILED, CANCELLED
}
```

```java
// TodoStatus.java
package com.xtfcg.orchestraresearch.memory.api;

public enum TodoStatus {
    PENDING, RUNNING, DONE, CANCELLED
}
```

```java
// MessageRole.java
package com.xtfcg.orchestraresearch.memory.api;

public enum MessageRole {
    USER, ASSISTANT
}
```

```java
// EntityType.java
package com.xtfcg.orchestraresearch.memory.api;

public enum EntityType {
    PERSON, ORGANIZATION, PRODUCT, METRIC, TERM, OTHER
}
```

```java
// MemoryType.java
package com.xtfcg.orchestraresearch.memory.api;

public enum MemoryType {
    SEMANTIC, EPISODIC, PREFERENCE
}
```

```java
// MemoryRecordType.java
package com.xtfcg.orchestraresearch.memory.api;

public enum MemoryRecordType {
    SEMANTIC, EPISODIC
}
```

```java
// MemoryScope.java
package com.xtfcg.orchestraresearch.memory.api;

public enum MemoryScope {
    CONVERSATION, PROJECT, GLOBAL
}
```

```java
// MemorySource.java
package com.xtfcg.orchestraresearch.memory.api;

public enum MemorySource {
    USER_EXPLICIT, USER_CONFIRMED, VERIFIED_TOOL, REPORT_ARTIFACT, MODEL_INFERENCE, CHITCHAT, LEGACY
}
```

```java
// MemoryStatus.java
package com.xtfcg.orchestraresearch.memory.api;

public enum MemoryStatus {
    ACTIVE, DELETED
}
```

```java
// EvidenceKind.java
package com.xtfcg.orchestraresearch.memory.api;

public enum EvidenceKind {
    MESSAGE, TOOL_RESULT, ARTIFACT, REPORT, PREFERENCE
}
```

```java
// AuditAction.java
package com.xtfcg.orchestraresearch.memory.api;

public enum AuditAction {
    INSERT, UPDATE, DELETE, REJECT, PURGE
}
```

```java
// AdmissionOutcome.java
package com.xtfcg.orchestraresearch.memory.api;

public enum AdmissionOutcome {
    ACCEPT, REJECT
}
```

```java
// ContextSection.java
package com.xtfcg.orchestraresearch.memory.api;

public enum ContextSection {
    TASK, USER_PREFERENCES, RESUME_VIEW, WORKING_STATE,
    SESSION_SUMMARY, LONG_TERM_SEMANTIC, LONG_TERM_EPISODIC, RECENT_TURNS
}
```

- [x] **Step 4: 写 EvidenceRef**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/EvidenceRef.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvidenceRef {

    private EvidenceKind kind;
    private String ref;
    private String quote;
    private long observedAt;
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=EvidenceRefJsonTest test`

Expected: PASS。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/api src/test/java/com/xtfcg/orchestraresearch/memory/api/EvidenceRefJsonTest.java
git commit -m "feat(memory): add shared enums and EvidenceRef contract"
```

---

## Task 3: 工作记忆 DTO（TaskState / PartialTaskState / GroupPartition / PartitionWrite / ResumeView）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskState.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/PartialTaskState.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/GroupPartition.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/PartitionWrite.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/ResumeView.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/TaskStateJsonTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/GroupPartitionJsonTest.java`

**Interfaces:**
- Produces: `TaskState`, `PartialTaskState`, `GroupPartition`, `PartitionWrite`, `ResumeView` and their nested types.
- Consumes: `MemorySchemaVersion`, enums, `EvidenceRef`.

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/TaskStateJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TaskStateJsonTest {

    @Test
    void jsonRoundTripPreservesStructuredState() {
        var original = TaskState.builder()
                .identity(TaskState.Identity.builder()
                        .conversationId("conv-1")
                        .taskId("task-1")
                        .build())
                .goal("调研新能源汽车市场")
                .constraints(List.of(TaskState.Constraint.builder()
                        .id("c1")
                        .text("报告用中文")
                        .source(MemorySource.USER_EXPLICIT)
                        .evidenceRefs(List.of(EvidenceRef.builder()
                                .kind(EvidenceKind.MESSAGE)
                                .ref("msg-1")
                                .quote("以后报告都用中文")
                                .observedAt(1L)
                                .build()))
                        .temporary(false)
                        .observedAt(2L)
                        .build()))
                .plan(List.of(TaskState.PlanItem.builder()
                        .id("p1")
                        .agent("researcherAgent")
                        .description("采集数据")
                        .status(PlanItemStatus.DONE)
                        .dependsOn(List.of())
                        .resultRef("artifact://a1")
                        .round(1)
                        .ordinal(0)
                        .build()))
                .toolResults(List.of(TaskState.ToolResultRef.builder()
                        .stepId("s1")
                        .tool("rag")
                        .status("SUCCESS")
                        .summary("命中 3 条")
                        .artifactRef("artifact://a1")
                        .observedAt(3L)
                        .build()))
                .todos(List.of(TaskState.Todo.builder()
                        .id("t1")
                        .text("补充数据")
                        .status(TodoStatus.PENDING)
                        .build()))
                .facts(List.of(TaskState.Fact.builder()
                        .key("market:size")
                        .text("2026 年销量增长 30%")
                        .evidenceRefs(List.of(EvidenceRef.builder()
                                .kind(EvidenceKind.TOOL_RESULT)
                                .ref("s1")
                                .observedAt(4L)
                                .build()))
                        .confidence(0.9)
                        .source(MemorySource.VERIFIED_TOOL)
                        .observedAt(5L)
                        .build()))
                .entities(List.of(TaskState.Entity.builder()
                        .key("ORG:acme")
                        .type(EntityType.ORGANIZATION)
                        .name("Acme")
                        .attributes(Map.of("ticker", "ACME"))
                        .evidenceRefs(List.of(EvidenceRef.builder()
                                .kind(EvidenceKind.REPORT)
                                .ref("r1")
                                .observedAt(6L)
                                .build()))
                        .confidence(0.8)
                        .firstSeenRound(1)
                        .updatedAt(7L)
                        .build()))
                .openQuestions(List.of("政策补贴是否延续？"))
                .rollingSummary("已完成采集，待分析")
                .status(TaskStatus.RUNNING)
                .step(2)
                .createdAt(10L)
                .updatedAt(20L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), TaskState.class);

        assertThat(restored.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(restored.getIdentity().getConversationId()).isEqualTo("conv-1");
        assertThat(restored.getIdentity().getTaskId()).isEqualTo("task-1");
        assertThat(restored.getGoal()).isEqualTo("调研新能源汽车市场");
        assertThat(restored.getConstraints()).hasSize(1);
        assertThat(restored.getConstraints().get(0).getSource()).isEqualTo(MemorySource.USER_EXPLICIT);
        assertThat(restored.getPlan().get(0).getStatus()).isEqualTo(PlanItemStatus.DONE);
        assertThat(restored.getToolResults().get(0).getArtifactRef()).isEqualTo("artifact://a1");
        assertThat(restored.getTodos().get(0).getStatus()).isEqualTo(TodoStatus.PENDING);
        assertThat(restored.getFacts().get(0).getConfidence()).isEqualTo(0.9);
        assertThat(restored.getEntities().get(0).getAttributes()).containsEntry("ticker", "ACME");
        assertThat(restored.getOpenQuestions()).containsExactly("政策补贴是否延续？");
        assertThat(restored.getRollingSummary()).isEqualTo("已完成采集，待分析");
        assertThat(restored.getStatus()).isEqualTo(TaskStatus.RUNNING);
        assertThat(restored.getStep()).isEqualTo(2);
        assertThat(restored.getCreatedAt()).isEqualTo(10L);
        assertThat(restored.getUpdatedAt()).isEqualTo(20L);
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/GroupPartitionJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GroupPartitionJsonTest {

    @Test
    void jsonRoundTripPreservesPartitionAndPartialState() {
        var partial = PartialTaskState.builder()
                .constraintsAdd(List.of(TaskState.Constraint.builder()
                        .id("c1")
                        .text("报告用中文")
                        .source(MemorySource.USER_EXPLICIT)
                        .observedAt(1L)
                        .build()))
                .toolResultsAdd(List.of(TaskState.ToolResultRef.builder()
                        .stepId("s1")
                        .tool("search")
                        .status("SUCCESS")
                        .summary("命中 2 条")
                        .observedAt(2L)
                        .build()))
                .entitiesUpsert(List.of(TaskState.Entity.builder()
                        .key("METRIC:growth")
                        .type(EntityType.METRIC)
                        .name("增长率")
                        .attributes(java.util.Map.of("value", "30%"))
                        .confidence(0.9)
                        .firstSeenRound(1)
                        .updatedAt(3L)
                        .build()))
                .rollingSummary("采集完成")
                .build();

        var original = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1")
                        .taskId("task-1")
                        .groupId("batch-1#0")
                        .build())
                .batchId("batch-1")
                .ordinal(1)
                .writer("researcherAgent")
                .round(2)
                .seq(3L)
                .status(PartitionStatus.COMPLETED)
                .state(partial)
                .updatedAt(4L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), GroupPartition.class);

        assertThat(restored.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(restored.getIdentity().getGroupId()).isEqualTo("batch-1#0");
        assertThat(restored.getBatchId()).isEqualTo("batch-1");
        assertThat(restored.getOrdinal()).isEqualTo(1);
        assertThat(restored.getWriter()).isEqualTo("researcherAgent");
        assertThat(restored.getRound()).isEqualTo(2);
        assertThat(restored.getSeq()).isEqualTo(3L);
        assertThat(restored.getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(restored.getState().getConstraintsAdd().get(0).getSource()).isEqualTo(MemorySource.USER_EXPLICIT);
        assertThat(restored.getState().getToolResultsAdd().get(0).getStepId()).isEqualTo("s1");
        assertThat(restored.getState().getEntitiesUpsert().get(0).getAttributes()).containsEntry("value", "30%");
        assertThat(restored.getState().getRollingSummary()).isEqualTo("采集完成");
        assertThat(restored.getUpdatedAt()).isEqualTo(4L);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=TaskStateJsonTest,GroupPartitionJsonTest test`

Expected: 编译失败，提示找不到 `TaskState` / `GroupPartition` 等类型。

- [x] **Step 3: 写 TaskState**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskState.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskState {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private Identity identity;
    private String goal;
    @Builder.Default
    private List<Constraint> constraints = new ArrayList<>();
    @Builder.Default
    private List<PlanItem> plan = new ArrayList<>();
    @Builder.Default
    private List<ToolResultRef> toolResults = new ArrayList<>();
    @Builder.Default
    private List<Todo> todos = new ArrayList<>();
    @Builder.Default
    private List<Fact> facts = new ArrayList<>();
    @Builder.Default
    private List<Entity> entities = new ArrayList<>();
    @Builder.Default
    private List<String> openQuestions = new ArrayList<>();
    private String rollingSummary;
    private TaskStatus status;
    private int step;
    private long createdAt;
    private long updatedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Identity {
        private String conversationId;
        private String taskId;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Constraint {
        private String id;
        private String text;
        private MemorySource source;
        @Builder.Default
        private List<EvidenceRef> evidenceRefs = new ArrayList<>();
        private boolean temporary;
        private long observedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlanItem {
        private String id;
        private String agent;
        private String description;
        private PlanItemStatus status;
        @Builder.Default
        private List<String> dependsOn = new ArrayList<>();
        private String resultRef;
        private int round;
        private int ordinal;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ToolResultRef {
        private String stepId;
        private String tool;
        private String status;
        private String summary;
        private String artifactRef;
        private long observedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Todo {
        private String id;
        private String text;
        private TodoStatus status;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Fact {
        private String key;
        private String text;
        @Builder.Default
        private List<EvidenceRef> evidenceRefs = new ArrayList<>();
        private double confidence;
        private MemorySource source;
        private long observedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Entity {
        private String key;
        private EntityType type;
        private String name;
        @Builder.Default
        private Map<String, String> attributes = new java.util.LinkedHashMap<>();
        @Builder.Default
        private List<EvidenceRef> evidenceRefs = new ArrayList<>();
        private double confidence;
        private int firstSeenRound;
        private long updatedAt;
    }
}
```

- [x] **Step 4: 写 PartialTaskState / GroupPartition / PartitionWrite / ResumeView**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/PartialTaskState.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PartialTaskState {

    private String goal;
    @Builder.Default
    private List<TaskState.Constraint> constraintsAdd = new ArrayList<>();
    @Builder.Default
    private List<String> constraintsRemove = new ArrayList<>();
    @Builder.Default
    private List<TaskState.PlanItem> planUpsert = new ArrayList<>();
    @Builder.Default
    private List<TaskState.ToolResultRef> toolResultsAdd = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Todo> todosUpsert = new ArrayList<>();
    @Builder.Default
    private List<String> todosRemove = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Fact> factsAdd = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Entity> entitiesUpsert = new ArrayList<>();
    @Builder.Default
    private List<String> openQuestionsAdd = new ArrayList<>();
    @Builder.Default
    private List<String> resolveQuestions = new ArrayList<>();
    private String rollingSummary;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/GroupPartition.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupPartition {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private Identity identity;
    private String batchId;
    private int ordinal;
    private String writer;
    private int round;
    private long seq;
    private PartitionStatus status;
    private PartialTaskState state;
    private long updatedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Identity {
        private String conversationId;
        private String taskId;
        private String groupId;
    }
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/PartitionWrite.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PartitionWrite {

    private String writeId;
    private String taskId;
    private String groupId;
    private long seq;
    private PartialTaskState partial;
    private long observedAt;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/ResumeView.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResumeView {

    private String targetTask;
    @Builder.Default
    private List<SubTaskSnapshot> subTaskChain = new ArrayList<>();
    private int executedIndex;
    private boolean finished;
    private long updatedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubTaskSnapshot {
        private String agent;
        private String subTask;
        private int maxStep;
        private String result;
        private String groupId;
        private Integer round;
        private Integer ordinal;
        private PartitionStatus status;
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=TaskStateJsonTest,GroupPartitionJsonTest test`

Expected: PASS。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskState.java src/main/java/com/xtfcg/orchestraresearch/memory/api/PartialTaskState.java src/main/java/com/xtfcg/orchestraresearch/memory/api/GroupPartition.java src/main/java/com/xtfcg/orchestraresearch/memory/api/PartitionWrite.java src/main/java/com/xtfcg/orchestraresearch/memory/api/ResumeView.java src/test/java/com/xtfcg/orchestraresearch/memory/api/TaskStateJsonTest.java src/test/java/com/xtfcg/orchestraresearch/memory/api/GroupPartitionJsonTest.java
git commit -m "feat(memory): add working memory partition DTOs"
```

---

## Task 4: 短期记忆 DTO（SessionState）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/SessionState.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/SessionStateJsonTest.java`

**Interfaces:**
- Produces: `SessionState` with nested `RecentMessage` and `TaskRef`.
- Consumes: `TaskStatus`, `MessageRole`, `TaskState.Constraint`, `MemorySchemaVersion`.

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/SessionStateJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SessionStateJsonTest {

    @Test
    void jsonRoundTripPreservesWindowAndSummary() {
        var original = SessionState.builder()
                .conversationId("conv-1")
                .rollingSummary("用户偏好中文报告")
                .recentMessages(List.of(
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("调研新能源汽车").taskId("task-1").at(1L).build(),
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.ASSISTANT).text("已完成初稿").taskId("task-1").at(2L).build(),
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("再补充出口数据").taskId("task-2").at(3L).build()))
                .lastTaskId("task-2")
                .unfinishedTaskId("task-2")
                .taskRefs(List.of(SessionState.TaskRef.builder()
                        .taskId("task-1")
                        .goal("调研新能源汽车")
                        .status(TaskStatus.SUCCEEDED)
                        .summary("初稿完成")
                        .artifactRefs(List.of("artifact://r1"))
                        .endedAt(4L)
                        .build()))
                .activeConstraints(List.of(TaskState.Constraint.builder()
                        .id("c1")
                        .text("这次先给 3 条")
                        .source(MemorySource.USER_EXPLICIT)
                        .temporary(true)
                        .observedAt(5L)
                        .build()))
                .summaryUpdatedAt(6L)
                .updatedAt(7L)
                .expiresAt(8L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), SessionState.class);

        assertThat(restored.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(restored.getConversationId()).isEqualTo("conv-1");
        assertThat(restored.getRollingSummary()).isEqualTo("用户偏好中文报告");
        assertThat(restored.getRecentMessages()).hasSize(3);
        assertThat(restored.getRecentMessages().get(0).getRole()).isEqualTo(MessageRole.USER);
        assertThat(restored.getRecentMessages().get(2).getTaskId()).isEqualTo("task-2");
        assertThat(restored.getLastTaskId()).isEqualTo("task-2");
        assertThat(restored.getUnfinishedTaskId()).isEqualTo("task-2");
        assertThat(restored.getTaskRefs().get(0).getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(restored.getTaskRefs().get(0).getArtifactRefs()).containsExactly("artifact://r1");
        assertThat(restored.getActiveConstraints().get(0).isTemporary()).isTrue();
        assertThat(restored.getSummaryUpdatedAt()).isEqualTo(6L);
        assertThat(restored.getUpdatedAt()).isEqualTo(7L);
        assertThat(restored.getExpiresAt()).isEqualTo(8L);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=SessionStateJsonTest test`

Expected: 编译失败，提示找不到 `SessionState`。

- [x] **Step 3: 写 SessionState**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/SessionState.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SessionState {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private String conversationId;
    private String rollingSummary;
    @Builder.Default
    private List<RecentMessage> recentMessages = new ArrayList<>();
    private String lastTaskId;
    private String unfinishedTaskId;
    @Builder.Default
    private List<TaskRef> taskRefs = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Constraint> activeConstraints = new ArrayList<>();
    private Long summaryUpdatedAt;
    private long updatedAt;
    private long expiresAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RecentMessage {
        private MessageRole role;
        private String text;
        private String taskId;
        private long at;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TaskRef {
        private String taskId;
        private String goal;
        private TaskStatus status;
        private String summary;
        @Builder.Default
        private List<String> artifactRefs = new ArrayList<>();
        private long endedAt;
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=SessionStateJsonTest test`

Expected: PASS。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/api/SessionState.java src/test/java/com/xtfcg/orchestraresearch/memory/api/SessionStateJsonTest.java
git commit -m "feat(memory): add short-term session state DTO"
```

---

## Task 5: 晋升与长期记忆 DTO（MemoryCandidate / AdmissionDecision / MemoryRecord / AuditEntry / UserPreference）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryCandidate.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/AdmissionDecision.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryRecord.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/AuditEntry.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/UserPreference.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermDtoJsonTest.java`

**Interfaces:**
- Produces: `MemoryCandidate`, `AdmissionDecision`, `MemoryRecord`, `AuditEntry`, `UserPreference` and nested types.
- Consumes: enums, `EvidenceRef`.

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermDtoJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LongTermDtoJsonTest {

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("以后报告都用中文")
                .observedAt(1L)
                .build();
    }

    @Test
    void candidateRoundTrip() {
        var original = MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("user-1")
                .memoryKey("report.language")
                .value("中文")
                .summary("报告默认中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(2L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), MemoryCandidate.class);

        assertThat(restored.getType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(restored.getScope()).isEqualTo(MemoryScope.GLOBAL);
        assertThat(restored.getMemoryKey()).isEqualTo("report.language");
        assertThat(restored.getEvidence()).hasSize(1);
        assertThat(restored.getEvidence().get(0).getKind()).isEqualTo(EvidenceKind.MESSAGE);
    }

    @Test
    void admissionDecisionRoundTrip() {
        var original = AdmissionDecision.builder()
                .candidateId("cand-1")
                .accepted(true)
                .outcome(AdmissionOutcome.ACCEPT)
                .ruleResults(List.of(AdmissionDecision.RuleResult.builder()
                        .ruleId("EVIDENCE_REQUIRED").passed(true).reason("有原文引用").build()))
                .reason("用户明确表达")
                .decidedAt(3L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), AdmissionDecision.class);

        assertThat(restored.isAccepted()).isTrue();
        assertThat(restored.getOutcome()).isEqualTo(AdmissionOutcome.ACCEPT);
        assertThat(restored.getRuleResults().get(0).getRuleId()).isEqualTo("EVIDENCE_REQUIRED");
    }

    @Test
    void memoryRecordAndAuditRoundTrip() {
        var record = MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("global")
                .memoryKey("report.language")
                .value("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(4L)
                .updatedAt(5L)
                .build();

        var restoredRecord = JSONUtil.toBean(JSONUtil.toJsonStr(record), MemoryRecord.class);
        assertThat(restoredRecord.getRecordType()).isEqualTo(MemoryRecordType.SEMANTIC);
        assertThat(restoredRecord.getMemoryKey()).isEqualTo("report.language");
        assertThat(restoredRecord.getEvidence()).hasSize(1);

        var audit = AuditEntry.builder()
                .auditId(11L)
                .memoryType(MemoryType.SEMANTIC)
                .memoryId(10L)
                .candidateId("cand-1")
                .memoryKey("report.language")
                .action(AuditAction.INSERT)
                .newValue("中文")
                .decisionFactors(AuditEntry.DecisionFactors.builder()
                        .sourceCredibility(1.0).confidence(0.95).observedAt(2L).evidenceCount(1).build())
                .reason("准入通过")
                .actor("system")
                .createdAt(6L)
                .build();

        var restoredAudit = JSONUtil.toBean(JSONUtil.toJsonStr(audit), AuditEntry.class);
        assertThat(restoredAudit.getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(restoredAudit.getDecisionFactors().getEvidenceCount()).isEqualTo(1);
    }

    @Test
    void userPreferenceRoundTrip() {
        var original = UserPreference.builder()
                .id(20L)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("user-1")
                .prefKey("report.language")
                .prefValue("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(7L)
                .updatedAt(8L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), UserPreference.class);

        assertThat(restored.getScope()).isEqualTo(MemoryScope.GLOBAL);
        assertThat(restored.getOwnerKey()).isEqualTo("user-1");
        assertThat(restored.getPrefKey()).isEqualTo("report.language");
        assertThat(restored.getPrefValue()).isEqualTo("中文");
        assertThat(restored.getStatus()).isEqualTo(MemoryStatus.ACTIVE);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=LongTermDtoJsonTest test`

Expected: 编译失败，提示找不到 `MemoryCandidate` 等类型。

- [x] **Step 3: 写 MemoryCandidate / AdmissionDecision**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryCandidate.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemoryCandidate {

    private String candidateId;
    private MemoryType type;
    private MemoryScope scope;
    private String ownerKey;
    private String memoryKey;
    private String value;
    private String summary;
    private double confidence;
    private MemorySource source;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
    private boolean temporary;
    private long observedAt;
    private String originTaskId;
    private String originConversationId;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/AdmissionDecision.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdmissionDecision {

    private String candidateId;
    private boolean accepted;
    private AdmissionOutcome outcome;
    @Builder.Default
    private List<RuleResult> ruleResults = new ArrayList<>();
    private String reason;
    private long decidedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RuleResult {
        private String ruleId;
        private boolean passed;
        private String reason;
    }
}
```

- [x] **Step 4: 写 MemoryRecord / AuditEntry / UserPreference**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryRecord.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemoryRecord {

    private Long id;
    private MemoryRecordType recordType;
    private MemoryScope scope;
    private String ownerKey;
    private String memoryKey;
    private String taskId;
    private String conversationId;
    private String goal;
    private String value;
    private String summary;
    private TaskStatus outcome;
    private double confidence;
    private MemorySource source;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
    @Builder.Default
    private List<String> artifactRefs = new ArrayList<>();
    private int version;
    private MemoryStatus status;
    private long validFrom;
    private long updatedAt;
    private Long deletedAt;
    private Long expiresAt;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/AuditEntry.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditEntry {

    private Long auditId;
    private MemoryType memoryType;
    private Long memoryId;
    private String candidateId;
    private String memoryKey;
    private AuditAction action;
    private String oldValue;
    private String newValue;
    private DecisionFactors decisionFactors;
    private String reason;
    private String actor;
    private long createdAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DecisionFactors {
        private double sourceCredibility;
        private double confidence;
        private long observedAt;
        private int evidenceCount;
    }
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/UserPreference.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserPreference {

    private Long id;
    private MemoryScope scope;
    private String ownerKey;
    private String prefKey;
    private String prefValue;
    private double confidence;
    private MemorySource source;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
    private int version;
    private MemoryStatus status;
    private long validFrom;
    private long updatedAt;
    private Long deletedAt;
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=LongTermDtoJsonTest test`

Expected: PASS。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryCandidate.java src/main/java/com/xtfcg/orchestraresearch/memory/api/AdmissionDecision.java src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryRecord.java src/main/java/com/xtfcg/orchestraresearch/memory/api/AuditEntry.java src/main/java/com/xtfcg/orchestraresearch/memory/api/UserPreference.java src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermDtoJsonTest.java
git commit -m "feat(memory): add promotion and long-term DTOs"
```

---

## Task 6: API 接口与上下文窗口 DTO

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskMemoryCoordinator.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextAssembler.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySession.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskOutcome.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextRequest.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextBlock.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextBundle.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/ContextBundleJsonTest.java`

**Interfaces:**
- Produces: `TaskMemoryCoordinator`, `ContextAssembler`, `MemorySession`, `TaskOutcome`, `ContextRequest`, `ContextBlock`, `ContextBundle`.
- Consumes: all earlier DTOs/enums.

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/ContextBundleJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ContextBundleJsonTest {

    @Test
    void jsonRoundTripPreservesBlocksAndOmissions() {
        var original = ContextBundle.builder()
                .blocks(List.of(
                        ContextBlock.builder()
                                .section(ContextSection.TASK)
                                .priority(100)
                                .content("调研新能源汽车市场")
                                .provenance(ContextBlock.Provenance.builder()
                                        .layer("TASK").id("task-1").timestamp(1L).source("user").build())
                                .build(),
                        ContextBlock.builder()
                                .section(ContextSection.USER_PREFERENCES)
                                .priority(95)
                                .content("报告语言：中文")
                                .provenance(ContextBlock.Provenance.builder()
                                        .layer("PREFERENCE").id("pref-1").timestamp(2L).source("USER_EXPLICIT").build())
                                .build()))
                .estimatedTokens(120)
                .omittedSections(List.of(ContextSection.LONG_TERM_EPISODIC))
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), ContextBundle.class);

        assertThat(restored.getBlocks()).hasSize(2);
        assertThat(restored.getBlocks().get(0).getSection()).isEqualTo(ContextSection.TASK);
        assertThat(restored.getBlocks().get(0).getPriority()).isEqualTo(100);
        assertThat(restored.getBlocks().get(0).getProvenance().getLayer()).isEqualTo("TASK");
        assertThat(restored.getBlocks().get(1).getSection()).isEqualTo(ContextSection.USER_PREFERENCES);
        assertThat(restored.getEstimatedTokens()).isEqualTo(120);
        assertThat(restored.getOmittedSections()).containsExactly(ContextSection.LONG_TERM_EPISODIC);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=ContextBundleJsonTest test`

Expected: 编译失败，提示找不到 `ContextBundle` 等类型。

- [x] **Step 3: 写两个接口**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskMemoryCoordinator.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

/**
 * Agent 唯一记忆入口：生命周期、分区写入、合并与晋升统一从这里走。
 */
public interface TaskMemoryCoordinator {

    MemorySession begin(String conversationId, String userId, String userText);

    ContextBundle assemble(MemorySession session, int tokenBudget);

    void onStepCompleted(MemorySession session, PartitionWrite write);

    TaskState merge(MemorySession session);

    void onTaskFinished(MemorySession session, TaskOutcome outcome);

    void onTaskCancelled(MemorySession session, String reason);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextAssembler.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

/**
 * 读侧上下文装配：只读记忆，不写任何存储。
 */
public interface ContextAssembler {

    ContextBundle assemble(ContextRequest request);
}
```

- [x] **Step 4: 写 MemorySession / TaskOutcome**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySession.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemorySession {

    private String conversationId;
    private String taskId;
    private String ownerKey;
    private String userText;
    private boolean resumed;
    @Builder.Default
    private List<String> activePartitions = new ArrayList<>();
    @Builder.Default
    private List<UserPreference> preferenceCache = new ArrayList<>();
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskOutcome.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskOutcome {

    private String finalResult;
    /** 只允许 SUCCEEDED / FAILED / CANCELLED。 */
    private TaskStatus status;
    @Builder.Default
    private List<TaskState.ToolResultRef> toolResultRefs = new ArrayList<>();
    @Builder.Default
    private List<EvidenceRef> artifactRefs = new ArrayList<>();
    @Builder.Default
    private List<MemoryCandidate> modelCandidates = new ArrayList<>();
}
```

- [x] **Step 5: 写上下文 DTO**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextRequest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextRequest {

    private String conversationId;
    private String userId;
    private String ownerKey;
    private String taskId;
    private String taskText;
    private int tokenBudget;
    private boolean includeLongTerm;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextBlock.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextBlock {

    private ContextSection section;
    private int priority;
    private String content;
    private Provenance provenance;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Provenance {
        private String layer;
        private String id;
        private Double score;
        private Long timestamp;
        private String source;
    }
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextBundle.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextBundle {

    @Builder.Default
    private List<ContextBlock> blocks = new ArrayList<>();
    private int estimatedTokens;
    @Builder.Default
    private List<ContextSection> omittedSections = new ArrayList<>();
}
```

- [x] **Step 6: 运行测试**

Run: `mvn -q -Dtest=ContextBundleJsonTest test`

Expected: PASS。

- [x] **Step 7: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskMemoryCoordinator.java src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextAssembler.java src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySession.java src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskOutcome.java src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextRequest.java src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextBlock.java src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextBundle.java src/test/java/com/xtfcg/orchestraresearch/memory/api/ContextBundleJsonTest.java
git commit -m "feat(memory): add coordinator and context assembly contracts"
```

---

## Final Verification

- [x] `mvn -q -DskipTests compile` → BUILD SUCCESS。
- [x] `mvn -q -Dtest=DefaultLlmProviderTest,EvidenceRefJsonTest,TaskStateJsonTest,GroupPartitionJsonTest,SessionStateJsonTest,LongTermDtoJsonTest,ContextBundleJsonTest,MigrationCheckTest test` → 全部 PASS。
- [x] `git status --short` → 只包含本阶段新增/修改文件，无意外改动。
- [x] 检查 `memory.api` 下没有 `TaskSnapshot`、`memory_semantic`、`memory_episodic`、`memory_audit` 等 v1 概念；`TaskSnapshot` 只会在阶段 2 的 `memory.working` 内部出现。
- [x] 检查 `LlmProvider` 是全项目唯一获取 `ChatModel` 的接缝（`AiConfig` 不再直接注入 `ChatModel`）。
