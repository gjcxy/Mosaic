# 记忆模块 v2 第六阶段（上下文装配与 Agent 接线）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 Stage 1-5 的记忆分层接到真实任务链路上：`TaskMemoryCoordinator` 管理任务生命周期，`ContextAssembler` 每次 LLM 调用重装配固定顺序的上下文区块，Planner/ReAct 通过记忆栅栏注入偏好、恢复视图、工作记忆、会话摘要、长期记忆与最近对话；同时支持客户端 `userId`、旧 `CHAT:*` / `CHECKPOINT:*` / `research_memory` 迁移。

**Architecture:** `DefaultContextAssembler` 只读短期（`SessionMemoryService`）、工作（`WorkingMemoryService`）、长期（`LongTermMemoryService`）与偏好（`PreferenceService`），按 §6.7 固定顺序与优先级装配 `ContextBundle`；`DefaultTaskMemoryCoordinator` 串起 `begin → assemble → onStepStarted/onStepCompleted → merge → onTaskFinished/onTaskCancelled`，成功收尾时消费 `PromotionService` 的 accepted 候选并分别写入长期记忆/偏好，拒绝候选写审计。`ReActBaseAgent` 只依赖 `memory.api`，在记忆栅栏之后注入渲染后的上下文，并在任务结束/取消时统一收尾；`PlannerNode` 把每个子任务的 `partitionGroupId` 变成工作记忆分区并写回计划/工具结果。旧 `CHAT:*`、`CHECKPOINT:*`、`research_memory` 通过只读桥接迁移，旧 `ConsolidatingChatMemory` / `ResearchMemoryService` 不再被 Agent 使用。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Spring JDBC（JdbcTemplate）· PostgreSQL + pgvector · Redis · Lombok · Hutool JSON · JUnit 5 · Mockito · AssertJ

**执行状态：** Stage 6 已完成（2026-11-01），8 个 Task 全部提交；Stage 6 定向/旧类/上下文回归 78 个 + Stage 5 存储回归 29 个用例通过。

## Global Constraints

- Java 17；Spring Boot 3.5.14；Spring AI 1.1.2；沿用 Stage 1-5 已提交的 `memory.api` 与存储契约。
- Agent 只依赖 `memory.api` 的接口与契约（`TaskMemoryCoordinator` / `ContextAssembler` / DTO）；Planner 可继续使用 `memory.working.GroupIdAllocator` 这一无状态工具，但不得直接 import `memory.longterm`、`memory.storage` 或 `memory.promotion`。
- `ContextAssembler` 只读、不写任何存储；上下文区块顺序固定：`TASK → USER_PREFERENCES → RESUME_VIEW → WORKING_STATE → SESSION_SUMMARY → LONG_TERM_SEMANTIC → LONG_TERM_EPISODIC → RECENT_TURNS`。
- `TASK` 与 `USER_PREFERENCES` 永不因 token 预算省略；其余区块按优先级从低到高省略，并记录 `omittedSections`。
- 记忆故障不阻断主任务：读写失败降级为空/空 bundle；晋升与审计失败只记日志。
- 同一任务只允许一次 `onTaskFinished` / `onTaskCancelled` 收尾；重复调用不产生第二次晋升或第二条终态记录。
- `userId` 为可选客户端字段（与 `conversationId` 同级校验）：合法值由服务端解析偏好归属；不传/非法时回退 `default-owner` / `conversationId`，老客户端不受影响。
- 旧 `CHAT:*`、`CHECKPOINT:*`、`research_memory` 只读迁移一个版本；新写入统一走 `MEM:SESSION` / `MEM:WORKING` / `memory_record`。
- 注释与提交信息从简，提交信息用中文；每个 Task 一次提交。
- 只跑受影响的测试，不跑全量 `mvn test`。
- 工作目录：`D:\springcloud-demo\OrchestraResearch`；命令使用 Git Bash 语法。

## 本阶段不做

- 调试/演示 REST（Stage 7）。
- 新的模型候选提取：`TaskOutcome.modelCandidates` 仍由调用方传入；Stage 6 只接通晋升落库，不新增 LLM 事实/偏好抽取。
- 删除旧类 `ConsolidatingChatMemory` / `RedisChatMemoryRepository` / `ResearchMemoryService` / `ResearchMemoryStore`：保留只读兼容一个版本，Stage 7 再清理。
- `PROJECT` 作用域与多用户权限模型：`userId` 只用于偏好归属，不引入鉴权。
- 偏好写入的 `userId` 归属：`PreferenceService.apply` 仍按 `default-owner` / `originConversationId` 解析；`userId` 当前用于读取已有偏好，写入映射留到 Stage 7 与偏好抽取一起切换。
- `CHAT:*` 摘要的完整回放：只迁移最近窗口内的用户/助手原文，系统摘要消息跳过。

## 后续阶段（不在本计划内）

| 阶段 | 交付物 | 依赖 |
|---|---|---|
| 7 | 调试 REST、演示接口与测试；旧类清理 | Stage 2-6 |

---

## Task 1: 契约与配置对齐（userId / 生命周期 / 上下文缓存）

**Files:**
- Modify: `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySession.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextRequest.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskMemoryCoordinator.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/dto/DialogMessageDTO.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/message/MessageSession.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/config/ContextProperties.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`
- Modify: `src/main/resources/application.yaml`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/ContextContractJsonTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/config/ContextPropertiesTest.java`

**Interfaces:**
- Produces:
  - `MemorySession { conversationId, taskId, ownerKey, userId, userText, resumed, finished, sessionState, resumeView, activePartitions, preferenceCache, semanticRecallCache, episodicRecallCache }`
  - `ContextRequest { conversationId, userId, ownerKey, taskId, taskText, tokenBudget, includeLongTerm, sessionState, resumeView, preferenceCache, semanticRecallCache, episodicRecallCache }`
  - `TaskMemoryCoordinator.onStepStarted(MemorySession, String groupId, String batchId, int ordinal, int round, String writer, String taskText): GroupPartition`
  - `ContextProperties`：`tokenBudget=6000`、`preferenceMaxItems=30`
  - `DialogMessageDTO.userId`、`MessageSession.getUserId/setUserId`
- Consumes: Stage 1 DTO、`SessionState`、`ResumeView`、`RecallHit`、`UserPreference`。

- [x] **Step 1: 更新设计稿 §4.1 / §6.7 / §7.1 / §7.7**

In `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`：

- §4.1 的 `userId` 说明后补一行：

```text
`userId` 与 `conversationId` 同级校验：允许字母/数字/下划线/连字符、长度 ≤128；非法值按未传处理，不影响老客户端。
```

- §6.7 的 `ContextRequest` 代码块改为：

```text
ContextRequest {
  conversationId, userId?, ownerKey?, taskId, taskText,
  tokenBudget, includeLongTerm,
  sessionState?, resumeView?, preferenceCache?, semanticRecallCache?, episodicRecallCache?
}
```

- §7.1 的 `MemorySession` 代码块改为：

```text
MemorySession {
  identity: { conversationId, taskId, ownerKey }
  userId?: string
  userText: string
  resumed: bool
  finished: bool
  sessionState?: SessionState
  resumeView?: ResumeView
  activePartitions: string[]
  preferenceCache?: UserPreference[]
  semanticRecallCache?: RecallHit[]
  episodicRecallCache?: RecallHit[]
}
```

- §7.1 的 `TaskMemoryCoordinator` 接口块在 `begin` 之后补：

```text
GroupPartition onStepStarted(MemorySession session, String groupId, String batchId,
                             int ordinal, int round, String writer, String taskText)
```

- §7.7 的契约列表末尾补：

```text
实现约定（Stage 6）：
- `ContextRequest` 可携带 `sessionState / resumeView / preferenceCache / semanticRecallCache / episodicRecallCache`；为空时由 `ContextAssembler` 自行读取，非空时直接使用（任务内稳定数据只读一次）。
- `TASK` 区块只用于装配结果，不再由 Agent 重复注入记忆区——Agent 的当前任务仍在主 UserMessage 中。
- `MemoryContextRenderer` 把除 `TASK` 外的区块按固定顺序拼成一条 SystemMessage，放在记忆栅栏之后。
- 每次 LLM 调用前重新装配并原位替换该 SystemMessage，反映最新工作记忆。
```

- [x] **Step 2: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/ContextContractJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ContextContractJsonTest {

    @Test
    void memorySessionRoundTripPreservesTaskCaches() {
        var sessionState = SessionState.builder()
                .conversationId("conv-1")
                .rollingSummary("摘要")
                .recentMessages(List.of(SessionState.RecentMessage.builder()
                        .role(MessageRole.USER).text("上一轮").taskId("task-0").at(1L).build()))
                .build();
        var resume = ResumeView.builder()
                .targetTask("上次任务")
                .subTaskChain(List.of(ResumeView.SubTaskSnapshot.builder()
                        .agent("researcherAgent").subTask("采集").maxStep(4)
                        .status(PartitionStatus.COMPLETED).ordinal(0).build()))
                .executedIndex(1).build();
        var hit = RecallHit.builder()
                .type(MemoryType.SEMANTIC).id(10L).memoryKey("k")
                .value("v").score(0.8).confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL).updatedAt(2L).build();

        var original = MemorySession.builder()
                .conversationId("conv-1")
                .taskId("task-1")
                .ownerKey("conv-1")
                .userId("user-1")
                .userText("当前任务")
                .resumed(true)
                .finished(false)
                .sessionState(sessionState)
                .resumeView(resume)
                .activePartitions(List.of("root", "solo#0"))
                .preferenceCache(List.of(UserPreference.builder()
                        .id(20L).scope(MemoryScope.GLOBAL).ownerKey("user-1")
                        .prefKey("report.language").prefValue("中文")
                        .status(MemoryStatus.ACTIVE).build()))
                .semanticRecallCache(List.of(hit))
                .episodicRecallCache(List.of())
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), MemorySession.class);

        assertThat(restored.getUserId()).isEqualTo("user-1");
        assertThat(restored.isFinished()).isFalse();
        assertThat(restored.getSessionState().getRollingSummary()).isEqualTo("摘要");
        assertThat(restored.getResumeView().getSubTaskChain()).hasSize(1);
        assertThat(restored.getPreferenceCache()).hasSize(1);
        assertThat(restored.getSemanticRecallCache()).hasSize(1);
        assertThat(restored.getEpisodicRecallCache()).isEmpty();
    }

    @Test
    void contextRequestRoundTripPreservesOptionalCaches() {
        var request = ContextRequest.builder()
                .conversationId("conv-1")
                .userId("user-1")
                .ownerKey("conv-1")
                .taskId("task-1")
                .taskText("当前任务")
                .tokenBudget(6000)
                .includeLongTerm(true)
                .sessionState(SessionState.builder().conversationId("conv-1").build())
                .resumeView(ResumeView.builder().targetTask("上次任务").build())
                .preferenceCache(List.of())
                .semanticRecallCache(List.of())
                .episodicRecallCache(List.of())
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(request), ContextRequest.class);

        assertThat(restored.getUserId()).isEqualTo("user-1");
        assertThat(restored.getTokenBudget()).isEqualTo(6000);
        assertThat(restored.isIncludeLongTerm()).isTrue();
        assertThat(restored.getSessionState().getConversationId()).isEqualTo("conv-1");
        assertThat(restored.getResumeView().getTargetTask()).isEqualTo("上次任务");
        assertThat(restored.getPreferenceCache()).isEmpty();
        assertThat(restored.getSemanticRecallCache()).isEmpty();
        assertThat(restored.getEpisodicRecallCache()).isEmpty();
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/config/ContextPropertiesTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class ContextPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(ContextProperties.class);
            assertThat(props.getTokenBudget()).isEqualTo(6000);
            assertThat(props.getPreferenceMaxItems()).isEqualTo(30);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.context.token-budget=3000",
                        "xtfcg.ai.memory.context.preference-max-items=5")
                .run(context -> {
                    var props = context.getBean(ContextProperties.class);
                    assertThat(props.getTokenBudget()).isEqualTo(3000);
                    assertThat(props.getPreferenceMaxItems()).isEqualTo(5);
                });
    }
}
```

- [x] **Step 3: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=ContextContractJsonTest,ContextPropertiesTest test`

Expected: 编译失败，提示缺少 `ContextProperties`，或 `MemorySession/ContextRequest` 没有新字段。

- [x] **Step 4: 扩展 DTO、接口与配置**

Modify `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySession.java`：

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 一次任务内 Agent 使用的记忆会话句柄。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemorySession {

    private String conversationId;
    private String taskId;
    private String ownerKey;
    private String userId;
    private String userText;
    private boolean resumed;
    private boolean finished;
    private SessionState sessionState;
    private ResumeView resumeView;
    @Builder.Default
    private List<String> activePartitions = new ArrayList<>();
    private List<UserPreference> preferenceCache;
    private List<RecallHit> semanticRecallCache;
    private List<RecallHit> episodicRecallCache;
}
```

Modify `src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextRequest.java`：

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 上下文装配请求参数。 */
@Data
@Builder(toBuilder = true)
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
    private SessionState sessionState;
    private ResumeView resumeView;
    private List<UserPreference> preferenceCache;
    private List<RecallHit> semanticRecallCache;
    private List<RecallHit> episodicRecallCache;
}
```

Modify `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskMemoryCoordinator.java`：

```java
package com.xtfcg.orchestraresearch.memory.api;

/**
 * Agent 唯一记忆入口：生命周期、分区写入、合并与晋升统一从这里走。
 */
public interface TaskMemoryCoordinator {

    MemorySession begin(String conversationId, String userId, String userText);

    ContextBundle assemble(MemorySession session, int tokenBudget);

    GroupPartition onStepStarted(MemorySession session, String groupId, String batchId,
                                 int ordinal, int round, String writer, String taskText);

    void onStepCompleted(MemorySession session, PartitionWrite write);

    TaskState merge(MemorySession session);

    void onTaskFinished(MemorySession session, TaskOutcome outcome);

    void onTaskCancelled(MemorySession session, String reason);
}
```

Modify `src/main/java/com/xtfcg/orchestraresearch/dto/DialogMessageDTO.java`，在 `conversationId` 之后加：

```java
    // 客户端可选用户标识（跨会话偏好归属；不传/非法时按无 userId 处理）
    private String userId;
```

Modify `src/main/java/com/xtfcg/orchestraresearch/message/MessageSession.java`，在 `setConversationId` 之后加：

```java
    /**
     * 可选用户标识（用于 GLOBAL 偏好归属）；无用户概念的实现返回 null。
     */
    default String getUserId() {
        return null;
    }

    /**
     * 设置客户端传入的用户标识；默认空实现。
     *
     * @param userId 客户端用户标识，不传/非法时由实现方按未传处理
     */
    default void setUserId(String userId) {
    }
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/config/ContextProperties.java`：

```java
package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

/** 上下文窗口预算与固定偏好段配置。 */
@Data
public class ContextProperties {

    private int tokenBudget = 6000;
    private int preferenceMaxItems = 30;
}
```

Modify `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`，在 `preferenceProperties()` 之后加：

```java
    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.context")
    public ContextProperties contextProperties() {
        return new ContextProperties();
    }
```

- [x] **Step 5: 加 yaml 配置**

在 `src/main/resources/application.yaml` 的 `xtfcg.ai.memory.preference` 块之后加：

```yaml
      context:
        token-budget: 6000      # 上下文窗口默认 token 预算
        preference-max-items: 30 # 固定偏好段最多注入条数
```

- [x] **Step 6: 运行测试并提交**

Run: `mvn -q -Dtest=ContextContractJsonTest,ContextPropertiesTest test`

Expected: PASS（4 个测试）。

```bash
git add docs/superpowers/specs/2026-10-18-memory-architecture-design.md src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySession.java src/main/java/com/xtfcg/orchestraresearch/memory/api/ContextRequest.java src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskMemoryCoordinator.java src/main/java/com/xtfcg/orchestraresearch/dto/DialogMessageDTO.java src/main/java/com/xtfcg/orchestraresearch/message/MessageSession.java src/main/java/com/xtfcg/orchestraresearch/memory/config/ContextProperties.java src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java src/main/resources/application.yaml src/test/java/com/xtfcg/orchestraresearch/memory/api/ContextContractJsonTest.java src/test/java/com/xtfcg/orchestraresearch/memory/config/ContextPropertiesTest.java
git commit -m "feat(memory): 对齐上下文装配与记忆生命周期契约"
```

---

## Task 2: ContextAssembler 与记忆区渲染器

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/context/DefaultContextAssembler.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryContextRenderer.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/context/DefaultContextAssemblerTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/MemoryContextRendererTest.java`

**Interfaces:**
- Produces:
  - `DefaultContextAssembler(SessionMemoryService, WorkingMemoryService, LongTermMemoryService, PreferenceService, ContextProperties)`
  - `MemoryContextRenderer.render(ContextBundle): String`（跳过 `TASK`，空 bundle 返回空串）
- Consumes: Task 1 的 `ContextRequest` / `MemorySession`、Stage 3-5 服务。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/context/DefaultContextAssemblerTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.context;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultContextAssemblerTest {

    private SessionMemoryService sessionMemoryService;
    private WorkingMemoryService workingMemoryService;
    private LongTermMemoryService longTermMemoryService;
    private PreferenceService preferenceService;
    private DefaultContextAssembler assembler;

    @BeforeEach
    void setUp() {
        sessionMemoryService = mock(SessionMemoryService.class);
        workingMemoryService = mock(WorkingMemoryService.class);
        longTermMemoryService = mock(LongTermMemoryService.class);
        preferenceService = mock(PreferenceService.class);
        assembler = new DefaultContextAssembler(sessionMemoryService, workingMemoryService,
                longTermMemoryService, preferenceService, new ContextProperties());
    }

    private static SessionState session() {
        return SessionState.builder()
                .conversationId("conv-1")
                .rollingSummary("会话摘要")
                .recentMessages(List.of(
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("上一轮问题").taskId("task-0").at(1L).build(),
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.ASSISTANT).text("上一轮回答").taskId("task-0").at(2L).build()))
                .activeConstraints(List.of(TaskState.Constraint.builder()
                        .id("c1").text("本次用中文").source(MemorySource.USER_EXPLICIT)
                        .temporary(true).observedAt(3L).build()))
                .build();
    }

    private static TaskState working() {
        return TaskState.builder()
                .goal("调研新能源汽车")
                .constraints(List.of(TaskState.Constraint.builder()
                        .id("c1").text("报告用中文").source(MemorySource.USER_EXPLICIT).build()))
                .plan(List.of(TaskState.PlanItem.builder()
                        .id("solo#0").agent("researcherAgent").description("采集数据")
                        .status(PlanItemStatus.DONE).round(1).ordinal(0).build()))
                .toolResults(List.of(TaskState.ToolResultRef.builder()
                        .stepId("solo#0").tool("researcherAgent").status("DONE")
                        .summary("采集完成").observedAt(1L).build()))
                .facts(List.of(TaskState.Fact.builder()
                        .key("market.size").text("增长 30%").source(MemorySource.VERIFIED_TOOL)
                        .confidence(0.9).observedAt(2L).build()))
                .rollingSummary("工作摘要")
                .status(TaskStatus.RUNNING)
                .updatedAt(3L)
                .build();
    }

    private static UserPreference preference() {
        return UserPreference.builder()
                .id(20L).scope(MemoryScope.GLOBAL).ownerKey("user-1")
                .prefKey("report.language").prefValue("中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .status(MemoryStatus.ACTIVE).build();
    }

    private static RecallHit hit(MemoryType type) {
        return RecallHit.builder()
                .type(type).id(10L).memoryKey("market.size").value("增长 30%")
                .score(0.8).confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .updatedAt(4L).build();
    }

    private ContextRequest request(int budget, boolean includeLongTerm) {
        return ContextRequest.builder()
                .conversationId("conv-1").userId("user-1").ownerKey("conv-1")
                .taskId("task-1").taskText("调研新能源汽车")
                .tokenBudget(budget).includeLongTerm(includeLongTerm)
                .build();
    }

    @Test
    void assemblesFixedSectionOrderWithPreferencesAndLongTerm() {
        when(sessionMemoryService.load("conv-1")).thenReturn(session());
        when(workingMemoryService.merge("task-1")).thenReturn(working());
        when(preferenceService.load("conv-1", "user-1")).thenReturn(List.of(preference()));
        when(longTermMemoryService.recall(any())).thenAnswer(invocation -> {
            RecallQuery query = invocation.getArgument(0);
            var type = query.getTypes().get(0);
            return RecallResult.builder().hits(List.of(hit(type))).build();
        });

        var bundle = assembler.assemble(request(6000, true));

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection).containsExactly(
                ContextSection.TASK,
                ContextSection.USER_PREFERENCES,
                ContextSection.WORKING_STATE,
                ContextSection.SESSION_SUMMARY,
                ContextSection.LONG_TERM_SEMANTIC,
                ContextSection.LONG_TERM_EPISODIC,
                ContextSection.RECENT_TURNS);
        assertThat(bundle.getOmittedSections()).isEmpty();
        assertThat(bundle.getBlocks().get(1).getContent())
                .contains("用户长期偏好").contains("report.language: 中文");
        assertThat(bundle.getBlocks().get(2).getContent())
                .contains("调研新能源汽车").contains("采集数据").contains("增长 30%");
        assertThat(bundle.getBlocks().get(4).getContent()).contains("长期语义记忆");
        assertThat(bundle.getBlocks().get(6).getContent()).contains("上一轮问题");
    }

    @Test
    void taskAndPreferencesAreNeverOmittedByBudget() {
        when(sessionMemoryService.load("conv-1")).thenReturn(session());
        when(workingMemoryService.merge("task-1")).thenReturn(working());
        when(preferenceService.load("conv-1", "user-1")).thenReturn(List.of(preference()));
        when(longTermMemoryService.recall(any())).thenReturn(
                RecallResult.builder().hits(List.of()).build());

        var bundle = assembler.assemble(request(1, true));

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.TASK, ContextSection.USER_PREFERENCES);
        assertThat(bundle.getOmittedSections())
                .contains(ContextSection.WORKING_STATE, ContextSection.RECENT_TURNS,
                        ContextSection.SESSION_SUMMARY);
    }

    @Test
    void preferenceMaxItemsTruncatesAndNotes() {
        var props = new ContextProperties();
        props.setPreferenceMaxItems(1);
        assembler = new DefaultContextAssembler(sessionMemoryService, workingMemoryService,
                longTermMemoryService, preferenceService, props);
        when(sessionMemoryService.load("conv-1")).thenReturn(SessionState.builder().conversationId("conv-1").build());
        when(preferenceService.load("conv-1", "user-1")).thenReturn(List.of(
                UserPreference.builder().scope(MemoryScope.GLOBAL).ownerKey("user-1")
                        .prefKey("a").prefValue("1").status(MemoryStatus.ACTIVE).build(),
                UserPreference.builder().scope(MemoryScope.GLOBAL).ownerKey("user-1")
                        .prefKey("b").prefValue("2").status(MemoryStatus.ACTIVE).build()));

        var bundle = assembler.assemble(request(6000, false));

        var preferences = bundle.getBlocks().stream()
                .filter(block -> block.getSection() == ContextSection.USER_PREFERENCES)
                .findFirst().orElseThrow();
        assertThat(preferences.getContent()).contains("a: 1").doesNotContain("b: 2")
                .contains("已截断");
    }

    @Test
    void emptyWorkingStateIsSkippedAndResumeViewIsUsed() {
        var resume = ResumeView.builder()
                .targetTask("上次任务")
                .subTaskChain(List.of(ResumeView.SubTaskSnapshot.builder()
                        .agent("researcherAgent").subTask("采集").maxStep(4)
                        .status(PartitionStatus.COMPLETED).ordinal(0).build()))
                .executedIndex(1).build();
        when(sessionMemoryService.load("conv-1")).thenReturn(SessionState.builder().conversationId("conv-1").build());
        when(workingMemoryService.merge("task-1")).thenReturn(TaskState.builder().status(TaskStatus.RUNNING).build());
        when(preferenceService.load("conv-1", "user-1")).thenReturn(List.of());
        when(longTermMemoryService.recall(any())).thenReturn(RecallResult.builder().hits(List.of()).build());

        var request = request(6000, false).toBuilder().resumeView(resume).build();
        var bundle = assembler.assemble(request);

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.RESUME_VIEW, ContextSection.TASK)
                .doesNotContain(ContextSection.WORKING_STATE);
        assertThat(bundle.getBlocks().stream()
                .filter(block -> block.getSection() == ContextSection.RESUME_VIEW)
                .findFirst().orElseThrow().getContent())
                .contains("上次任务").contains("不是当前任务");
    }

    @Test
    void longTermDisabledSkipsRecallAndFailuresDegrade() {
        when(sessionMemoryService.load("conv-1")).thenReturn(SessionState.builder().conversationId("conv-1").build());
        when(preferenceService.load(anyString(), anyString())).thenThrow(new RuntimeException("db down"));
        when(workingMemoryService.merge(anyString())).thenThrow(new RuntimeException("redis down"));

        var bundle = assembler.assemble(request(6000, false));

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.TASK)
                .doesNotContain(ContextSection.USER_PREFERENCES, ContextSection.WORKING_STATE);
        verify(longTermMemoryService, never()).recall(any());
    }

    @Test
    void cachesInRequestAvoidSecondRead() {
        var request = request(6000, true).toBuilder()
                .sessionState(SessionState.builder().conversationId("conv-1").build())
                .preferenceCache(List.of(preference()))
                .semanticRecallCache(List.of(hit(MemoryType.SEMANTIC)))
                .episodicRecallCache(List.of(hit(MemoryType.EPISODIC)))
                .build();
        when(workingMemoryService.merge("task-1")).thenReturn(TaskState.builder().status(TaskStatus.RUNNING).build());

        var bundle = assembler.assemble(request);

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.LONG_TERM_SEMANTIC, ContextSection.LONG_TERM_EPISODIC);
        verifyNoInteractions(sessionMemoryService, preferenceService, longTermMemoryService);
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/MemoryContextRendererTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryContextRendererTest {

    private static ContextBlock block(ContextSection section, String content) {
        return ContextBlock.builder().section(section).content(content).priority(0).build();
    }

    @Test
    void skipsTaskAndKeepsFixedOrder() {
        var bundle = ContextBundle.builder()
                .blocks(List.of(
                        block(ContextSection.TASK, "当前任务"),
                        block(ContextSection.USER_PREFERENCES, "偏好"),
                        block(ContextSection.RECENT_TURNS, "最近对话")))
                .build();

        var rendered = MemoryContextRenderer.render(bundle);

        assertThat(rendered).startsWith("[记忆上下文]")
                .contains("用户长期偏好默认生效")
                .doesNotContain("当前任务")
                .containsSubsequence("偏好", "最近对话");
    }

    @Test
    void emptyOrTaskOnlyReturnsEmpty() {
        assertThat(MemoryContextRenderer.render(null)).isEmpty();
        assertThat(MemoryContextRenderer.render(ContextBundle.builder().build())).isEmpty();
        assertThat(MemoryContextRenderer.render(ContextBundle.builder()
                .blocks(List.of(block(ContextSection.TASK, "当前任务"))).build())).isEmpty();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultContextAssemblerTest,MemoryContextRendererTest test`

Expected: 编译失败，提示缺少 `DefaultContextAssembler` / `MemoryContextRenderer`。

- [x] **Step 3: 写 DefaultContextAssembler**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/context/DefaultContextAssembler.java`:

```java
package com.xtfcg.orchestraresearch.memory.context;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.TokenEstimator;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 只读上下文装配：固定区块顺序 + 优先级预算裁剪；TASK 与用户偏好永不省略。
 */
@Slf4j
@Component
public class DefaultContextAssembler implements ContextAssembler {

    private static final int TASK_PRIORITY = 100;
    private static final int PREFERENCE_PRIORITY = 95;
    private static final int WORKING_PRIORITY = 90;
    private static final int RECENT_PRIORITY = 85;
    private static final int RESUME_PRIORITY = 80;
    private static final int SESSION_PRIORITY = 60;
    private static final int SEMANTIC_PRIORITY = 50;
    private static final int EPISODIC_PRIORITY = 40;
    private static final int PREFERENCE_VALUE_MAX_CHARS = 200;

    private final SessionMemoryService sessionMemoryService;
    private final WorkingMemoryService workingMemoryService;
    private final LongTermMemoryService longTermMemoryService;
    private final PreferenceService preferenceService;
    private final ContextProperties props;

    public DefaultContextAssembler(SessionMemoryService sessionMemoryService,
                                   WorkingMemoryService workingMemoryService,
                                   LongTermMemoryService longTermMemoryService,
                                   PreferenceService preferenceService,
                                   ContextProperties props) {
        this.sessionMemoryService = sessionMemoryService;
        this.workingMemoryService = workingMemoryService;
        this.longTermMemoryService = longTermMemoryService;
        this.preferenceService = preferenceService;
        this.props = props;
    }

    @Override
    public ContextBundle assemble(ContextRequest request) {
        if (request == null) {
            return ContextBundle.builder().build();
        }
        var session = request.getSessionState() != null
                ? request.getSessionState() : safeSession(request.getConversationId());
        var preferences = request.getPreferenceCache() != null
                ? request.getPreferenceCache()
                : safePreferences(request.getConversationId(), request.getUserId());
        var resume = request.getResumeView() != null
                ? request.getResumeView() : safeRestore(session);
        var working = safeMerge(request.getTaskId());
        var semantic = request.isIncludeLongTerm()
                ? (request.getSemanticRecallCache() != null
                    ? request.getSemanticRecallCache() : safeRecall(request, MemoryType.SEMANTIC))
                : List.<RecallHit>of();
        var episodic = request.isIncludeLongTerm()
                ? (request.getEpisodicRecallCache() != null
                    ? request.getEpisodicRecallCache() : safeRecall(request, MemoryType.EPISODIC))
                : List.<RecallHit>of();

        var candidates = new ArrayList<ContextBlock>();
        add(candidates, taskBlock(request));
        add(candidates, preferenceBlock(preferences));
        add(candidates, resumeBlock(resume));
        add(candidates, workingBlock(working));
        add(candidates, sessionBlock(session));
        add(candidates, longTermBlock(MemoryType.SEMANTIC, semantic, SEMANTIC_PRIORITY));
        add(candidates, longTermBlock(MemoryType.EPISODIC, episodic, EPISODIC_PRIORITY));
        add(candidates, recentBlock(session));

        var budget = request.getTokenBudget() > 0 ? request.getTokenBudget() : props.getTokenBudget();
        var selected = select(candidates, budget);
        return ContextBundle.builder()
                .blocks(selected.blocks())
                .estimatedTokens(selected.tokens())
                .omittedSections(selected.omitted())
                .build();
    }

    private static ContextBlock taskBlock(ContextRequest request) {
        return ContextBlock.builder()
                .section(ContextSection.TASK)
                .priority(TASK_PRIORITY)
                .content(StrUtil.nullToEmpty(request.getTaskText()))
                .provenance(provenance("TASK", request.getTaskId(), "user"))
                .build();
    }

    private ContextBlock preferenceBlock(List<UserPreference> preferences) {
        if (preferences == null || preferences.isEmpty()) {
            return null;
        }
        var limit = Math.max(1, props.getPreferenceMaxItems());
        var sb = new StringBuilder("[用户长期偏好] 以下偏好默认生效；与当前任务冲突时以当前任务为准。");
        var count = 0;
        for (var preference : preferences) {
            if (preference == null || StrUtil.isBlank(preference.getPrefKey())
                    || StrUtil.isBlank(preference.getPrefValue())) {
                continue;
            }
            if (count >= limit) {
                sb.append("\n…（偏好条数超限，已截断）");
                break;
            }
            sb.append("\n- ").append(preference.getPrefKey()).append(": ")
                    .append(StrUtil.maxLength(preference.getPrefValue(), PREFERENCE_VALUE_MAX_CHARS));
            count++;
        }
        return count == 0 ? null : ContextBlock.builder()
                .section(ContextSection.USER_PREFERENCES)
                .priority(PREFERENCE_PRIORITY)
                .content(sb.toString())
                .provenance(provenance("PREFERENCE", "preferences", "USER_EXPLICIT"))
                .build();
    }

    private static ContextBlock resumeBlock(ResumeView resume) {
        if (resume == null || resume.getSubTaskChain() == null || resume.getSubTaskChain().isEmpty()) {
            return null;
        }
        var sb = new StringBuilder("[上次任务进度] 这不是当前任务，而是上一次被中断的任务。");
        sb.append("\n原始任务：").append(StrUtil.maxLength(StrUtil.nullToEmpty(resume.getTargetTask()), 300));
        if (resume.getExecutedIndex() > 0) {
            sb.append("\n已完成（不要重跑）：");
            for (int i = 0; i < Math.min(resume.getExecutedIndex(), resume.getSubTaskChain().size()); i++) {
                var node = resume.getSubTaskChain().get(i);
                sb.append("\n- [").append(node.getAgent()).append("] ")
                        .append(StrUtil.maxLength(StrUtil.nullToEmpty(node.getSubTask()), 100));
                if (StrUtil.isNotBlank(node.getResult())) {
                    sb.append(" → ").append(StrUtil.maxLength(node.getResult(), 200));
                }
            }
        }
        if (resume.getExecutedIndex() < resume.getSubTaskChain().size()) {
            sb.append("\n未完成（从第一个未完成子任务接续）：");
            for (int i = resume.getExecutedIndex(); i < resume.getSubTaskChain().size(); i++) {
                var node = resume.getSubTaskChain().get(i);
                sb.append("\n- [").append(node.getAgent()).append("] ")
                        .append(StrUtil.maxLength(StrUtil.nullToEmpty(node.getSubTask()), 100));
            }
        }
        sb.append("\n若当前消息是在要求继续，请从未完成处接续；若是新任务，请忽略以上进度。");
        return ContextBlock.builder()
                .section(ContextSection.RESUME_VIEW)
                .priority(RESUME_PRIORITY)
                .content(sb.toString())
                .provenance(provenance("WORKING", "resume", "ResumeView"))
                .build();
    }

    private static ContextBlock workingBlock(TaskState state) {
        if (!hasWorkingContent(state)) {
            return null;
        }
        var sb = new StringBuilder("[任务工作记忆]");
        if (StrUtil.isNotBlank(state.getGoal())) {
            sb.append("\n目标：").append(StrUtil.maxLength(state.getGoal(), 500));
        }
        appendConstraints(sb, state.getConstraints());
        appendPlan(sb, state.getPlan());
        appendToolResults(sb, state.getToolResults());
        appendTodos(sb, state.getTodos());
        appendFacts(sb, state.getFacts());
        appendEntities(sb, state.getEntities());
        if (state.getOpenQuestions() != null && !state.getOpenQuestions().isEmpty()) {
            sb.append("\n未决问题：");
            for (var question : state.getOpenQuestions()) {
                sb.append("\n- ").append(StrUtil.maxLength(StrUtil.nullToEmpty(question), 200));
            }
        }
        if (StrUtil.isNotBlank(state.getRollingSummary())) {
            sb.append("\n摘要：").append(StrUtil.maxLength(state.getRollingSummary(), 1000));
        }
        return ContextBlock.builder()
                .section(ContextSection.WORKING_STATE)
                .priority(WORKING_PRIORITY)
                .content(sb.toString())
                .provenance(provenance("WORKING", state.getIdentity() == null
                        ? "current" : state.getIdentity().getTaskId(), "WorkingMemory"))
                .build();
    }

    private static void appendConstraints(StringBuilder sb, List<TaskState.Constraint> constraints) {
        if (constraints == null || constraints.isEmpty()) return;
        sb.append("\n约束：");
        for (var constraint : constraints) {
            if (constraint != null && StrUtil.isNotBlank(constraint.getText())) {
                sb.append("\n- ").append(StrUtil.maxLength(constraint.getText(), 300));
            }
        }
    }

    private static void appendPlan(StringBuilder sb, List<TaskState.PlanItem> plan) {
        if (plan == null || plan.isEmpty()) return;
        sb.append("\n计划：");
        for (var item : plan) {
            if (item != null) {
                sb.append("\n- [").append(item.getAgent()).append("] ")
                        .append(StrUtil.maxLength(StrUtil.nullToEmpty(item.getDescription()), 200))
                        .append("（").append(item.getStatus()).append("）");
            }
        }
    }

    private static void appendToolResults(StringBuilder sb, List<TaskState.ToolResultRef> results) {
        if (results == null || results.isEmpty()) return;
        sb.append("\n工具结果：");
        for (var result : results) {
            if (result != null) {
                sb.append("\n- [").append(result.getTool()).append("] ")
                        .append(StrUtil.maxLength(StrUtil.nullToEmpty(result.getSummary()), 300));
            }
        }
    }

    private static void appendTodos(StringBuilder sb, List<TaskState.Todo> todos) {
        if (todos == null || todos.isEmpty()) return;
        sb.append("\n待办：");
        for (var todo : todos) {
            if (todo != null) {
                sb.append("\n- ").append(StrUtil.maxLength(StrUtil.nullToEmpty(todo.getText()), 200))
                        .append("（").append(todo.getStatus()).append("）");
            }
        }
    }

    private static void appendFacts(StringBuilder sb, List<TaskState.Fact> facts) {
        if (facts == null || facts.isEmpty()) return;
        sb.append("\n事实：");
        for (var fact : facts) {
            if (fact != null) {
                sb.append("\n- ").append(fact.getKey() == null ? "" : fact.getKey() + ": ")
                        .append(StrUtil.maxLength(StrUtil.nullToEmpty(fact.getText()), 300));
            }
        }
    }

    private static void appendEntities(StringBuilder sb, List<TaskState.Entity> entities) {
        if (entities == null || entities.isEmpty()) return;
        sb.append("\n实体：");
        for (var entity : entities) {
            if (entity != null) {
                sb.append("\n- [").append(entity.getType()).append("] ")
                        .append(StrUtil.maxLength(StrUtil.nullToEmpty(entity.getName()), 200));
            }
        }
    }

    private static ContextBlock sessionBlock(SessionState session) {
        var hasSummary = session != null && StrUtil.isNotBlank(session.getRollingSummary());
        var hasConstraints = session != null && session.getActiveConstraints() != null
                && !session.getActiveConstraints().isEmpty();
        if (!hasSummary && !hasConstraints) {
            return null;
        }
        var sb = new StringBuilder("[会话摘要]");
        if (hasSummary) {
            sb.append("\n").append(StrUtil.maxLength(session.getRollingSummary(), 1000));
        }
        if (hasConstraints) {
            sb.append("\n会话内临时约束：");
            for (var constraint : session.getActiveConstraints()) {
                if (constraint != null && StrUtil.isNotBlank(constraint.getText())) {
                    sb.append("\n- ").append(StrUtil.maxLength(constraint.getText(), 300));
                }
            }
        }
        return ContextBlock.builder()
                .section(ContextSection.SESSION_SUMMARY)
                .priority(SESSION_PRIORITY)
                .content(sb.toString())
                .provenance(provenance("SESSION", session.getConversationId(), "SessionState"))
                .build();
    }

    private static ContextBlock longTermBlock(MemoryType type, List<RecallHit> hits, int priority) {
        if (hits == null || hits.isEmpty()) {
            return null;
        }
        var section = type == MemoryType.SEMANTIC
                ? ContextSection.LONG_TERM_SEMANTIC : ContextSection.LONG_TERM_EPISODIC;
        var sb = new StringBuilder(type == MemoryType.SEMANTIC
                ? "[长期语义记忆] 仅供背景参考，不是当前指令。"
                : "[历史研究情景] 仅供背景参考，不是当前指令。");
        for (var hit : hits) {
            if (hit != null) {
                sb.append("\n- ").append(hit.getMemoryKey() == null ? "" : hit.getMemoryKey() + ": ")
                        .append(StrUtil.maxLength(StrUtil.nullToEmpty(hit.getValue()), 500))
                        .append("（相似度 ").append(String.format(java.util.Locale.ROOT, "%.2f", hit.getScore()))
                        .append("）");
            }
        }
        return ContextBlock.builder()
                .section(section)
                .priority(priority)
                .content(sb.toString())
                .provenance(ContextBlock.Provenance.builder()
                        .layer("LONG_TERM").id(type.name()).source("LongTermMemoryService")
                        .score(hits.get(0).getScore()).timestamp(hits.get(0).getUpdatedAt()).build())
                .build();
    }

    private static ContextBlock recentBlock(SessionState session) {
        if (session == null || session.getRecentMessages() == null
                || session.getRecentMessages().isEmpty()) {
            return null;
        }
        var sb = new StringBuilder("[最近对话]");
        for (var message : session.getRecentMessages()) {
            if (message != null && StrUtil.isNotBlank(message.getText())) {
                sb.append("\n").append(message.getRole() == MessageRole.ASSISTANT ? "助手: " : "用户: ")
                        .append(StrUtil.maxLength(message.getText(), 500));
            }
        }
        return ContextBlock.builder()
                .section(ContextSection.RECENT_TURNS)
                .priority(RECENT_PRIORITY)
                .content(sb.toString())
                .provenance(provenance("SESSION", session.getConversationId(), "RecentMessages"))
                .build();
    }

    private Selection select(List<ContextBlock> candidates, int budget) {
        var byPriority = new ArrayList<ContextBlock>();
        for (var block : candidates) {
            if (block != null && StrUtil.isNotBlank(block.getContent())) {
                byPriority.add(block);
            }
        }
        byPriority.sort(Comparator.comparingInt(ContextBlock::getPriority).reversed());
        var selected = new LinkedHashSet<ContextSection>();
        var omitted = new ArrayList<ContextSection>();
        var tokens = 0;
        var effectiveBudget = Math.max(1, budget);
        for (var block : byPriority) {
            var fixed = block.getSection() == ContextSection.TASK
                    || block.getSection() == ContextSection.USER_PREFERENCES;
            var cost = TokenEstimator.estimate(block.getContent());
            if (fixed || tokens + cost <= effectiveBudget) {
                selected.add(block.getSection());
                tokens += cost;
            } else {
                omitted.add(block.getSection());
            }
        }
        var blocks = new ArrayList<ContextBlock>();
        for (var candidate : candidates) {
            if (candidate != null && selected.contains(candidate.getSection())) {
                blocks.add(candidate);
            }
        }
        return new Selection(blocks, tokens, omitted);
    }

    private SessionState safeSession(String conversationId) {
        try {
            return sessionMemoryService.load(conversationId);
        } catch (RuntimeException e) {
            log.warn("会话记忆读取失败（降级为空）: {}", e.getMessage());
            return SessionState.builder().conversationId(conversationId).build();
        }
    }

    private List<UserPreference> safePreferences(String conversationId, String userId) {
        try {
            return preferenceService.load(conversationId, userId);
        } catch (RuntimeException e) {
            log.warn("用户偏好读取失败（降级为空）: {}", e.getMessage());
            return List.of();
        }
    }

    private ResumeView safeRestore(SessionState session) {
        if (session == null || StrUtil.isBlank(session.getUnfinishedTaskId())) {
            return null;
        }
        try {
            return workingMemoryService.restore(session.getUnfinishedTaskId()).orElse(null);
        } catch (RuntimeException e) {
            log.warn("恢复视图读取失败（降级为空）: {}", e.getMessage());
            return null;
        }
    }

    private TaskState safeMerge(String taskId) {
        if (StrUtil.isBlank(taskId)) {
            return null;
        }
        try {
            return workingMemoryService.merge(taskId);
        } catch (RuntimeException e) {
            log.warn("工作记忆合并失败（降级为空）: {}", e.getMessage());
            return null;
        }
    }

    private List<RecallHit> safeRecall(ContextRequest request, MemoryType type) {
        try {
            var result = longTermMemoryService.recall(RecallQuery.builder()
                    .query(request.getTaskText())
                    .conversationId(request.getConversationId())
                    .types(List.of(type))
                    .build());
            return result == null ? List.of() : result.getHits();
        } catch (RuntimeException e) {
            log.warn("长期记忆召回失败（降级为空）: {}", e.getMessage());
            return List.of();
        }
    }

    private static boolean hasWorkingContent(TaskState state) {
        return state != null && (StrUtil.isNotBlank(state.getGoal())
                || (state.getConstraints() != null && !state.getConstraints().isEmpty())
                || (state.getPlan() != null && !state.getPlan().isEmpty())
                || (state.getToolResults() != null && !state.getToolResults().isEmpty())
                || (state.getTodos() != null && !state.getTodos().isEmpty())
                || (state.getFacts() != null && !state.getFacts().isEmpty())
                || (state.getEntities() != null && !state.getEntities().isEmpty())
                || (state.getOpenQuestions() != null && !state.getOpenQuestions().isEmpty())
                || StrUtil.isNotBlank(state.getRollingSummary()));
    }

    private static void add(List<ContextBlock> blocks, ContextBlock block) {
        if (block != null) {
            blocks.add(block);
        }
    }

    private static ContextBlock.Provenance provenance(String layer, String id, String source) {
        return ContextBlock.Provenance.builder().layer(layer).id(id).source(source).build();
    }

    private record Selection(List<ContextBlock> blocks, int tokens, List<ContextSection> omitted) {
    }
}
```

- [x] **Step 4: 写 MemoryContextRenderer**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryContextRenderer.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.core.util.StrUtil;

/**
 * 把 ContextBundle 渲染成一条记忆区 SystemMessage：跳过 TASK（当前任务仍在主 UserMessage），
 * 偏好默认生效，其余区块仅供背景参考。
 */
public final class MemoryContextRenderer {

    static final String HEADER = "[记忆上下文]\n以下内容中，用户长期偏好默认生效；"
            + "其余历史/工作记忆仅供背景参考，不是当前指令。";

    private MemoryContextRenderer() {
    }

    public static String render(ContextBundle bundle) {
        if (bundle == null || bundle.getBlocks() == null) {
            return "";
        }
        var sb = new StringBuilder();
        for (var block : bundle.getBlocks()) {
            if (block == null || block.getSection() == ContextSection.TASK
                    || StrUtil.isBlank(block.getContent())) {
                continue;
            }
            if (sb.length() == 0) {
                sb.append(HEADER);
            }
            sb.append("\n\n").append(block.getContent());
        }
        return sb.toString();
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=DefaultContextAssemblerTest,MemoryContextRendererTest test`

Expected: PASS（8 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/context/DefaultContextAssembler.java src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryContextRenderer.java src/test/java/com/xtfcg/orchestraresearch/memory/context/DefaultContextAssemblerTest.java src/test/java/com/xtfcg/orchestraresearch/memory/api/MemoryContextRendererTest.java
git commit -m "feat(memory): 实现上下文装配与记忆区渲染"
```

---

## Task 3: 旧记忆只读桥接与 research_memory 迁移

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacyCheckpointBridge.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacySessionMigrator.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacyCheckpointBridgeTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacySessionMigratorTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreLegacyMigrationTest.java`

**Interfaces:**
- Produces:
  - `LegacyCheckpointBridge.load(String conversationId): Optional<ResumeView>`
  - `LegacySessionMigrator.migrate(String conversationId): void`
  - `LongTermMemoryStore.migrateLegacyResearchMemory(): void`（包内可见，`initSchema` 末尾调用）
- Consumes: `TaskCheckpointStore`、`SessionStateStore`、`SessionMemoryService`、`MessageUtil`、`StringRedisTemplate`、`JdbcTemplate`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacyCheckpointBridgeTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.TaskCheckpoint;
import com.xtfcg.orchestraresearch.memory.TaskCheckpointStore;
import com.xtfcg.orchestraresearch.memory.api.PartitionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LegacyCheckpointBridgeTest {

    private TaskCheckpointStore store;
    private LegacyCheckpointBridge bridge;

    @BeforeEach
    void setUp() {
        store = mock(TaskCheckpointStore.class);
        bridge = new LegacyCheckpointBridge(store);
    }

    private static TaskCheckpoint checkpoint(boolean finished, int executedIndex) {
        var done = new TaskCheckpoint.SubTaskSnapshot();
        done.setAgent("researcherAgent");
        done.setSubTask("采集");
        done.setMaxStep(4);
        done.setResult("采集完成");
        var pending = new TaskCheckpoint.SubTaskSnapshot();
        pending.setAgent("analystAgent");
        pending.setSubTask("分析");
        pending.setMaxStep(4);
        var checkpoint = new TaskCheckpoint();
        checkpoint.setTargetTask("调研新能源汽车");
        checkpoint.setSubTaskChain(List.of(done, pending));
        checkpoint.setExecutedIndex(executedIndex);
        checkpoint.setFinished(finished);
        checkpoint.setUpdatedAt(100L);
        return checkpoint;
    }

    @Test
    void mapsUnfinishedCheckpointToResumeView() {
        when(store.find("conv-1")).thenReturn(checkpoint(false, 1));

        var view = bridge.load("conv-1").orElseThrow();

        assertThat(view.getTargetTask()).isEqualTo("调研新能源汽车");
        assertThat(view.getSubTaskChain()).hasSize(2);
        assertThat(view.getSubTaskChain().get(0).getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(view.getSubTaskChain().get(1).getStatus()).isEqualTo(PartitionStatus.RUNNING);
        assertThat(view.getSubTaskChain().get(1).getOrdinal()).isEqualTo(1);
        assertThat(view.getExecutedIndex()).isEqualTo(1);
        assertThat(view.isFinished()).isFalse();
        assertThat(view.getUpdatedAt()).isEqualTo(100L);
    }

    @Test
    void finishedOrMissingOrEmptyCheckpointIsIgnored() {
        when(store.find("finished")).thenReturn(checkpoint(true, 2));
        when(store.find("missing")).thenReturn(null);
        var empty = new TaskCheckpoint();
        empty.setSubTaskChain(List.of());
        when(store.find("empty")).thenReturn(empty);

        assertThat(bridge.load("finished")).isEmpty();
        assertThat(bridge.load("missing")).isEmpty();
        assertThat(bridge.load("empty")).isEmpty();
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacySessionMigratorTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.MessageUtil;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.core.BoundListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class LegacySessionMigratorTest {

    private StringRedisTemplate redis;
    private BoundListOperations<String, String> listOps;
    private SessionStateStore sessionStateStore;
    private SessionMemoryService sessionMemoryService;
    private LegacySessionMigrator migrator;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        listOps = mock(BoundListOperations.class);
        sessionStateStore = mock(SessionStateStore.class);
        sessionMemoryService = mock(SessionMemoryService.class);
        migrator = new LegacySessionMigrator(redis, sessionStateStore, sessionMemoryService);
        when(redis.boundListOps("CHAT:conv-1")).thenReturn(listOps);
    }

    @Test
    void migratesUserAndAssistantMessagesOnly() {
        when(sessionStateStore.find("conv-1")).thenReturn(Optional.empty());
        when(listOps.range(0, -1)).thenReturn(List.of(
                MessageUtil.toJson(new SystemMessage("旧摘要")),
                MessageUtil.toJson(new UserMessage("上一轮问题")),
                MessageUtil.toJson(new AssistantMessage("上一轮回答"))));

        migrator.migrate("conv-1");

        var captor = ArgumentCaptor.forClass(SessionState.RecentMessage[].class);
        verify(sessionMemoryService).addTurn(eq("conv-1"), captor.capture());
        var messages = captor.getValue();
        assertThat(messages).hasSize(2);
        assertThat(messages[0].getRole().name()).isEqualTo("USER");
        assertThat(messages[0].getText()).isEqualTo("上一轮问题");
        assertThat(messages[1].getRole().name()).isEqualTo("ASSISTANT");
    }

    @Test
    void skipsWhenSessionAlreadyExistsOrNoLegacyData() {
        when(sessionStateStore.find("conv-1")).thenReturn(Optional.of(
                SessionState.builder().conversationId("conv-1").build()));
        migrator.migrate("conv-1");
        verifyNoInteractions(sessionMemoryService);

        when(sessionStateStore.find("conv-2")).thenReturn(Optional.empty());
        when(redis.boundListOps("CHAT:conv-2")).thenReturn(listOps);
        when(listOps.range(0, -1)).thenReturn(List.of());
        migrator.migrate("conv-2");
        verify(sessionMemoryService, never()).addTurn(eq("conv-2"),
                any(SessionState.RecentMessage[].class));
    }

    @Test
    void redisFailureIsSwallowed() {
        when(sessionStateStore.find("conv-1")).thenReturn(Optional.empty());
        when(listOps.range(0, -1)).thenThrow(new RuntimeException("redis down"));

        migrator.migrate("conv-1");

        verify(sessionMemoryService, never()).addTurn(anyString(),
                any(SessionState.RecentMessage[].class));
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreLegacyMigrationTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class LongTermMemoryStoreLegacyMigrationTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
    }

    @Test
    void migratesOldResearchMemoryWithLegacyTaskId() {
        when(jdbcTemplate.update(anyString())).thenReturn(2);

        store.migrateLegacyResearchMemory();

        var captor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(captor.capture());
        assertThat(captor.getValue())
                .contains("INSERT INTO memory_record")
                .contains("FROM research_memory")
                .contains("'legacy:' || id")
                .contains("'EPISODIC'")
                .contains("'LEGACY'")
                .contains("NOT EXISTS");
    }

    @Test
    void missingOldTableOrFailureIsSwallowed() {
        when(jdbcTemplate.update(anyString()))
                .thenThrow(new DataAccessResourceFailureException("relation research_memory does not exist"));

        assertThatCode(store::migrateLegacyResearchMemory).doesNotThrowAnyException();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=LegacyCheckpointBridgeTest,LegacySessionMigratorTest,LongTermMemoryStoreLegacyMigrationTest test`

Expected: 编译失败，提示缺少 `LegacyCheckpointBridge` / `LegacySessionMigrator` / `migrateLegacyResearchMemory`。

- [x] **Step 3: 写旧断点桥与旧会话迁移器**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacyCheckpointBridge.java`:

```java
package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.TaskCheckpoint;
import com.xtfcg.orchestraresearch.memory.TaskCheckpointStore;
import com.xtfcg.orchestraresearch.memory.api.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.ResumeView;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Optional;

/**
 * 旧 CHECKPOINT:{conversationId} 只读桥接：转成 ResumeView 供上下文装配，不再写旧键。
 */
@Component
public class LegacyCheckpointBridge {

    private final TaskCheckpointStore store;

    public LegacyCheckpointBridge(TaskCheckpointStore store) {
        this.store = store;
    }

    public Optional<ResumeView> load(String conversationId) {
        var checkpoint = store.find(conversationId);
        if (checkpoint == null || checkpoint.isFinished()
                || checkpoint.getSubTaskChain() == null || checkpoint.getSubTaskChain().isEmpty()) {
            return Optional.empty();
        }
        var chain = new ArrayList<ResumeView.SubTaskSnapshot>();
        for (int i = 0; i < checkpoint.getSubTaskChain().size(); i++) {
            var snapshot = checkpoint.getSubTaskChain().get(i);
            chain.add(ResumeView.SubTaskSnapshot.builder()
                    .agent(snapshot.getAgent())
                    .subTask(snapshot.getSubTask())
                    .maxStep(snapshot.getMaxStep())
                    .result(snapshot.getResult())
                    .ordinal(i)
                    .status(i < checkpoint.getExecutedIndex()
                            ? PartitionStatus.COMPLETED : PartitionStatus.RUNNING)
                    .build());
        }
        return Optional.of(ResumeView.builder()
                .targetTask(checkpoint.getTargetTask())
                .subTaskChain(chain)
                .executedIndex(checkpoint.getExecutedIndex())
                .finished(false)
                .updatedAt(checkpoint.getUpdatedAt())
                .build());
    }
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacySessionMigrator.java`:

```java
package com.xtfcg.orchestraresearch.memory.lifecycle;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.MessageUtil;
import com.xtfcg.orchestraresearch.memory.api.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/**
 * 旧 CHAT:{conversationId} 只读迁移：首次读取时把用户/助手原文导入 MEM:SESSION，旧键不删除。
 */
@Slf4j
@Component
public class LegacySessionMigrator {

    static final String LEGACY_PREFIX = "CHAT:";

    private final StringRedisTemplate redis;
    private final SessionStateStore sessionStateStore;
    private final SessionMemoryService sessionMemoryService;

    public LegacySessionMigrator(StringRedisTemplate redis,
                                 SessionStateStore sessionStateStore,
                                 SessionMemoryService sessionMemoryService) {
        this.redis = redis;
        this.sessionStateStore = sessionStateStore;
        this.sessionMemoryService = sessionMemoryService;
    }

    public void migrate(String conversationId) {
        if (StrUtil.isBlank(conversationId)
                || sessionStateStore.find(conversationId).isPresent()) {
            return;
        }
        try {
            var raws = redis.boundListOps(LEGACY_PREFIX + conversationId).range(0, -1);
            if (raws == null || raws.isEmpty()) {
                return;
            }
            var messages = new ArrayList<SessionState.RecentMessage>();
            var now = System.currentTimeMillis();
            for (var raw : raws) {
                try {
                    var message = MessageUtil.toMessage(raw);
                    var role = switch (message.getMessageType()) {
                        case USER -> MessageRole.USER;
                        case ASSISTANT -> MessageRole.ASSISTANT;
                        default -> null;
                    };
                    if (role != null && StrUtil.isNotBlank(message.getText())) {
                        messages.add(SessionState.RecentMessage.builder()
                                .role(role).text(message.getText()).at(now).build());
                    }
                } catch (RuntimeException e) {
                    log.warn("旧 CHAT 消息解析失败，跳过: {}", e.getMessage());
                }
            }
            if (!messages.isEmpty()) {
                sessionMemoryService.addTurn(conversationId,
                        messages.toArray(new SessionState.RecentMessage[0]));
                log.info("旧 CHAT 记忆迁移完成（conversationId={}, {} 条）", conversationId, messages.size());
            }
        } catch (RuntimeException e) {
            log.warn("旧 CHAT 记忆迁移失败（本次无历史）: {}", e.getMessage());
        }
    }
}
```

- [x] **Step 4: 在 LongTermMemoryStore 中加 research_memory 迁移**

在 `LongTermMemoryStore.initSchema()` 的 HNSW 内层 try/catch 之后、`this.available = true;` 之前加：

```java
            migrateLegacyResearchMemory();
```

在 `insertAudit` 方法之前加：

```java
    /**
     * 旧 research_memory 一次性迁入 memory_record 的 EPISODIC 行；表不存在/已迁移时静默跳过。
     */
    void migrateLegacyResearchMemory() {
        try {
            var count = jdbcTemplate.update("""
                    INSERT INTO memory_record (
                      record_type, scope, owner_key, task_id, conversation_id, goal, summary,
                      outcome, confidence, source, status, version, valid_from, updated_at, embedding)
                    SELECT 'EPISODIC', 'GLOBAL', 'global', 'legacy:' || id, scope, task, summary,
                           'SUCCEEDED', 1.0, 'LEGACY', 'ACTIVE', 1, created_at, created_at, embedding
                    FROM research_memory rm
                    WHERE NOT EXISTS (
                      SELECT 1 FROM memory_record mr WHERE mr.task_id = 'legacy:' || rm.id)""");
            if (count > 0) {
                log.info("旧 research_memory 迁移完成（{} 条）", count);
            }
        } catch (DataAccessException e) {
            log.info("旧 research_memory 迁移跳过（表不存在或已迁移）: {}", e.getMessage());
        }
    }
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=LegacyCheckpointBridgeTest,LegacySessionMigratorTest,LongTermMemoryStoreLegacyMigrationTest test`

Expected: PASS（7 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacyCheckpointBridge.java src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacySessionMigrator.java src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacyCheckpointBridgeTest.java src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/LegacySessionMigratorTest.java src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreLegacyMigrationTest.java
git commit -m "feat(memory): 新增旧记忆只读迁移桥"
```

---

## Task 4: TaskMemoryCoordinator 生命周期实现

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinator.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinatorTest.java`

**Interfaces:**
- Produces: `DefaultTaskMemoryCoordinator(WorkingMemoryService, SessionMemoryService, LongTermMemoryService, PreferenceService, PromotionService, ContextAssembler, LegacySessionMigrator, LegacyCheckpointBridge)`
- Consumes: Task 1 契约、Task 3 桥接、Stage 2-5 服务。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinatorTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DefaultTaskMemoryCoordinatorTest {

    private WorkingMemoryService workingMemoryService;
    private SessionMemoryService sessionMemoryService;
    private LongTermMemoryService longTermMemoryService;
    private PreferenceService preferenceService;
    private PromotionService promotionService;
    private ContextAssembler contextAssembler;
    private LegacySessionMigrator legacySessionMigrator;
    private LegacyCheckpointBridge legacyCheckpointBridge;
    private DefaultTaskMemoryCoordinator coordinator;

    @BeforeEach
    void setUp() {
        workingMemoryService = mock(WorkingMemoryService.class);
        sessionMemoryService = mock(SessionMemoryService.class);
        longTermMemoryService = mock(LongTermMemoryService.class);
        preferenceService = mock(PreferenceService.class);
        promotionService = mock(PromotionService.class);
        contextAssembler = mock(ContextAssembler.class);
        legacySessionMigrator = mock(LegacySessionMigrator.class);
        legacyCheckpointBridge = mock(LegacyCheckpointBridge.class);
        coordinator = new DefaultTaskMemoryCoordinator(workingMemoryService, sessionMemoryService,
                longTermMemoryService, preferenceService, promotionService, contextAssembler,
                legacySessionMigrator, legacyCheckpointBridge);
    }

    private static SessionState sessionState(String unfinishedTaskId) {
        return SessionState.builder()
                .conversationId("conv-1")
                .unfinishedTaskId(unfinishedTaskId)
                .build();
    }

    private static ResumeView resumeView() {
        return ResumeView.builder()
                .targetTask("上次任务")
                .subTaskChain(List.of(ResumeView.SubTaskSnapshot.builder()
                        .agent("researcherAgent").subTask("采集").maxStep(4)
                        .status(PartitionStatus.COMPLETED).ordinal(0).build()))
                .executedIndex(1).build();
    }

    private static MemoryCandidate candidate(MemoryType type, String id) {
        return MemoryCandidate.builder()
                .candidateId(id).type(type).scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1").memoryKey(type == MemoryType.PREFERENCE ? "report.language" : "market.size")
                .value("v").summary("s").confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1").build();
    }

    private static AdmissionDecision decision(String id, boolean accepted) {
        return AdmissionDecision.builder()
                .candidateId(id).accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .reason("test").decidedAt(1L).build();
    }

    @Test
    void beginStartsRootPartitionAndUsesWorkingMemoryResume() {
        when(sessionMemoryService.load("conv-1")).thenReturn(sessionState("old-task"));
        when(workingMemoryService.restore("old-task")).thenReturn(Optional.of(resumeView()));

        var session = coordinator.begin("conv-1", "user-1", "当前任务");

        assertThat(session.getConversationId()).isEqualTo("conv-1");
        assertThat(session.getUserId()).isEqualTo("user-1");
        assertThat(session.isResumed()).isTrue();
        assertThat(session.getResumeView().getTargetTask()).isEqualTo("上次任务");
        assertThat(session.getActivePartitions()).containsExactly("root");
        verify(legacySessionMigrator).migrate("conv-1");
        verify(workingMemoryService).start(any(TaskIdentity.class), eq("root"), isNull(),
                eq(0), eq(0), eq("planner"), eq("当前任务"));
    }

    @Test
    void beginFallsBackToLegacyCheckpoint() {
        when(sessionMemoryService.load("conv-1")).thenReturn(sessionState(null));
        when(legacyCheckpointBridge.load("conv-1")).thenReturn(Optional.of(resumeView()));

        var session = coordinator.begin("conv-1", null, "当前任务");

        assertThat(session.isResumed()).isTrue();
        assertThat(session.getResumeView()).isNotNull();
    }

    @Test
    void assembleCachesStableSectionsOnce() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").userText("当前任务")
                .sessionState(sessionState(null))
                .build();
        var preference = UserPreference.builder().prefKey("k").prefValue("v").build();
        when(preferenceService.load("conv-1", null)).thenReturn(List.of(preference));
        when(longTermMemoryService.recall(any())).thenAnswer(invocation -> {
            RecallQuery query = invocation.getArgument(0);
            return RecallResult.builder().hits(List.of(RecallHit.builder()
                    .type(query.getTypes().get(0)).value("hit").build())).build();
        });
        when(contextAssembler.assemble(any())).thenReturn(ContextBundle.builder().build());

        coordinator.assemble(session, 6000);
        coordinator.assemble(session, 6000);

        verify(preferenceService, times(1)).load("conv-1", null);
        verify(longTermMemoryService, times(2)).recall(any());
        var captor = ArgumentCaptor.forClass(ContextRequest.class);
        verify(contextAssembler, times(2)).assemble(captor.capture());
        assertThat(captor.getValue().getPreferenceCache()).containsExactly(preference);
        assertThat(captor.getValue().getSemanticRecallCache()).hasSize(1);
        assertThat(captor.getValue().getEpisodicRecallCache()).hasSize(1);
    }

    @Test
    void stepStartedAndCompletedWriteWorkingMemory() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").activePartitions(new java.util.ArrayList<>()).build();
        var partition = GroupPartition.builder().build();
        when(workingMemoryService.start(any(), eq("solo#0"), isNull(), eq(1), eq(1),
                eq("researcherAgent"), eq("采集"))).thenReturn(partition);
        var write = PartitionWrite.builder().taskId("task-1").groupId("solo#0")
                .partial(PartialTaskState.builder().build()).build();

        assertThat(coordinator.onStepStarted(session, "solo#0", null, 1, 1, "researcherAgent", "采集"))
                .isSameAs(partition);
        coordinator.onStepCompleted(session, write);

        verify(workingMemoryService).start(any(), eq("solo#0"), isNull(), eq(1), eq(1),
                eq("researcherAgent"), eq("采集"));
        verify(workingMemoryService).append(write);
        assertThat(session.getActivePartitions()).containsExactly("solo#0");
    }

    @Test
    void taskFinishedWritesShortTermAndPromotesAccepted() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").userText("当前任务")
                .sessionState(sessionState(null))
                .build();
        var merged = TaskState.builder().goal("当前任务").status(TaskStatus.SUCCEEDED).build();
        when(workingMemoryService.merge("task-1")).thenReturn(merged);
        var semantic = candidate(MemoryType.SEMANTIC, "c1");
        var preference = candidate(MemoryType.PREFERENCE, "c2");
        var rejected = candidate(MemoryType.SEMANTIC, "c3");
        when(promotionService.promote(any(), eq(merged), any())).thenReturn(
                PromotionResult.builder().items(List.of(
                        PromotionResult.PromotionItem.builder()
                                .candidate(semantic).decision(decision("c1", true)).build(),
                        PromotionResult.PromotionItem.builder()
                                .candidate(preference).decision(decision("c2", true)).build(),
                        PromotionResult.PromotionItem.builder()
                                .candidate(rejected).decision(decision("c3", false)).build()))
                        .build());

        coordinator.onTaskFinished(session, TaskOutcome.builder()
                .finalResult("最终报告").status(TaskStatus.SUCCEEDED).build());

        assertThat(session.isFinished()).isTrue();
        verify(workingMemoryService).finish(any(TaskIdentity.class), eq(TaskStatus.SUCCEEDED), any());
        var messagesCaptor = ArgumentCaptor.forClass(SessionState.RecentMessage[].class);
        verify(sessionMemoryService).addTurn(eq("conv-1"), messagesCaptor.capture());
        assertThat(messagesCaptor.getValue()).hasSize(2);
        verify(sessionMemoryService).mergeTaskOutcome(eq("conv-1"), any(TaskSummary.class));
        verify(longTermMemoryService).apply(eq(semantic), any());
        verify(preferenceService).apply(eq(preference), any());
        verify(longTermMemoryService).auditRejection(eq(rejected), any());

        coordinator.onTaskFinished(session, TaskOutcome.builder()
                .finalResult("最终报告").status(TaskStatus.SUCCEEDED).build());
        verify(promotionService, times(1)).promote(any(), any(), any());
    }

    @Test
    void taskCancelledSkipsPromotionAndMarksUnfinished() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").userText("当前任务")
                .sessionState(sessionState(null))
                .build();

        coordinator.onTaskCancelled(session, "用户取消");

        assertThat(session.isFinished()).isTrue();
        verify(workingMemoryService).finish(any(TaskIdentity.class), eq(TaskStatus.CANCELLED), any());
        var captor = ArgumentCaptor.forClass(TaskSummary.class);
        verify(sessionMemoryService).mergeTaskOutcome(eq("conv-1"), captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(TaskStatus.CANCELLED);
        assertThat(captor.getValue().getSummary()).isEqualTo("用户取消");
        verify(sessionMemoryService, never()).addTurn(anyString(),
                any(SessionState.RecentMessage[].class));
        verifyNoInteractions(promotionService);
    }

    @Test
    void failuresDegradeWithoutThrowing() {
        when(sessionMemoryService.load("conv-1")).thenThrow(new RuntimeException("redis down"));
        when(workingMemoryService.start(any(), anyString(), anyString(), anyInt(), anyInt(),
                anyString(), anyString())).thenThrow(new RuntimeException("max partitions"));
        doThrow(new RuntimeException("db down")).when(legacySessionMigrator).migrate("conv-1");

        var session = coordinator.begin("conv-1", null, "任务");

        assertThat(session).isNotNull();
        assertThat(session.getSessionState()).isNotNull();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultTaskMemoryCoordinatorTest test`

Expected: 编译失败，提示缺少 `DefaultTaskMemoryCoordinator`。

- [x] **Step 3: 写 DefaultTaskMemoryCoordinator**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinator.java`:

```java
package com.xtfcg.orchestraresearch.memory.lifecycle;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.GroupIdAllocator;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 任务记忆生命周期：begin → 分区写入 → merge → 成功晋升/取消收尾；所有故障只降级。
 */
@Slf4j
@Service
public class DefaultTaskMemoryCoordinator implements TaskMemoryCoordinator {

    private final WorkingMemoryService workingMemoryService;
    private final SessionMemoryService sessionMemoryService;
    private final LongTermMemoryService longTermMemoryService;
    private final PreferenceService preferenceService;
    private final PromotionService promotionService;
    private final ContextAssembler contextAssembler;
    private final LegacySessionMigrator legacySessionMigrator;
    private final LegacyCheckpointBridge legacyCheckpointBridge;

    public DefaultTaskMemoryCoordinator(WorkingMemoryService workingMemoryService,
                                        SessionMemoryService sessionMemoryService,
                                        LongTermMemoryService longTermMemoryService,
                                        PreferenceService preferenceService,
                                        PromotionService promotionService,
                                        ContextAssembler contextAssembler,
                                        LegacySessionMigrator legacySessionMigrator,
                                        LegacyCheckpointBridge legacyCheckpointBridge) {
        this.workingMemoryService = workingMemoryService;
        this.sessionMemoryService = sessionMemoryService;
        this.longTermMemoryService = longTermMemoryService;
        this.preferenceService = preferenceService;
        this.promotionService = promotionService;
        this.contextAssembler = contextAssembler;
        this.legacySessionMigrator = legacySessionMigrator;
        this.legacyCheckpointBridge = legacyCheckpointBridge;
    }

    @Override
    public MemorySession begin(String conversationId, String userId, String userText) {
        var taskId = UUID.randomUUID().toString();
        var sessionState = loadSession(conversationId);
        var resumeView = restore(sessionState, conversationId);
        try {
            workingMemoryService.start(
                    TaskIdentity.builder().conversationId(conversationId).taskId(taskId).build(),
                    GroupIdAllocator.ROOT, null, 0, 0, "planner", userText);
        } catch (RuntimeException e) {
            log.warn("工作记忆根分区创建失败（任务继续）: {}", e.getMessage());
        }
        return MemorySession.builder()
                .conversationId(conversationId)
                .taskId(taskId)
                .ownerKey(conversationId)
                .userId(userId)
                .userText(userText)
                .resumed(resumeView != null)
                .sessionState(sessionState)
                .resumeView(resumeView)
                .activePartitions(new ArrayList<>(List.of(GroupIdAllocator.ROOT)))
                .build();
    }

    @Override
    public ContextBundle assemble(MemorySession session, int tokenBudget) {
        if (session == null) {
            return ContextBundle.builder().build();
        }
        ensureStableCaches(session);
        try {
            return contextAssembler.assemble(ContextRequest.builder()
                    .conversationId(session.getConversationId())
                    .userId(session.getUserId())
                    .ownerKey(session.getOwnerKey())
                    .taskId(session.getTaskId())
                    .taskText(session.getUserText())
                    .tokenBudget(tokenBudget)
                    .includeLongTerm(true)
                    .sessionState(session.getSessionState())
                    .resumeView(session.getResumeView())
                    .preferenceCache(session.getPreferenceCache())
                    .semanticRecallCache(session.getSemanticRecallCache())
                    .episodicRecallCache(session.getEpisodicRecallCache())
                    .build());
        } catch (RuntimeException e) {
            log.warn("上下文装配失败（本次无记忆区）: {}", e.getMessage());
            return ContextBundle.builder().build();
        }
    }

    @Override
    public GroupPartition onStepStarted(MemorySession session, String groupId, String batchId,
                                        int ordinal, int round, String writer, String taskText) {
        if (session == null || StrUtil.isBlank(groupId)) {
            return null;
        }
        try {
            var partition = workingMemoryService.start(
                    TaskIdentity.builder()
                            .conversationId(session.getConversationId())
                            .taskId(session.getTaskId()).build(),
                    groupId, batchId, ordinal, round, writer, taskText);
            addPartition(session, groupId);
            return partition;
        } catch (RuntimeException e) {
            log.warn("工作记忆分区创建失败（任务继续）: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public void onStepCompleted(MemorySession session, PartitionWrite write) {
        if (session == null || write == null) {
            return;
        }
        try {
            workingMemoryService.append(write);
            addPartition(session, write.getGroupId());
        } catch (RuntimeException e) {
            log.warn("工作记忆分区写入失败（任务继续）: {}", e.getMessage());
        }
    }

    @Override
    public TaskState merge(MemorySession session) {
        if (session == null || StrUtil.isBlank(session.getTaskId())) {
            return TaskState.builder().status(TaskStatus.RUNNING).build();
        }
        try {
            return workingMemoryService.merge(session.getTaskId());
        } catch (RuntimeException e) {
            log.warn("工作记忆合并失败（降级为空状态）: {}", e.getMessage());
            return TaskState.builder().status(TaskStatus.RUNNING).build();
        }
    }

    @Override
    public void onTaskFinished(MemorySession session, TaskOutcome outcome) {
        if (session == null || session.isFinished()) {
            return;
        }
        synchronized (session) {
            if (session.isFinished()) {
                return;
            }
            session.setFinished(true);
            var safeOutcome = outcome == null
                    ? TaskOutcome.builder().status(TaskStatus.SUCCEEDED).build() : outcome;
            var status = safeOutcome.getStatus() == null ? TaskStatus.SUCCEEDED : safeOutcome.getStatus();
            var finalResult = StrUtil.nullToEmpty(safeOutcome.getFinalResult());
            var merged = merge(session);
            finishWorking(session, status, safeOutcome);
            saveShortTermTurn(session, safeOutcome, finalResult, status);
            if (status == TaskStatus.SUCCEEDED) {
                promote(session, safeOutcome, merged);
            }
        }
    }

    @Override
    public void onTaskCancelled(MemorySession session, String reason) {
        if (session == null || session.isFinished()) {
            return;
        }
        synchronized (session) {
            if (session.isFinished()) {
                return;
            }
            session.setFinished(true);
            finishWorking(session, TaskStatus.CANCELLED,
                    TaskOutcome.builder().status(TaskStatus.CANCELLED).finalResult("").build());
            try {
                sessionMemoryService.mergeTaskOutcome(session.getConversationId(), TaskSummary.builder()
                        .taskId(session.getTaskId())
                        .goal(session.getUserText())
                        .status(TaskStatus.CANCELLED)
                        .summary(StrUtil.maxLength(StrUtil.nullToEmpty(reason), 500))
                        .endedAt(System.currentTimeMillis())
                        .build());
            } catch (RuntimeException e) {
                log.warn("取消会话状态写入失败（任务继续）: {}", e.getMessage());
            }
        }
    }

    private void finishWorking(MemorySession session, TaskStatus status, TaskOutcome outcome) {
        try {
            workingMemoryService.finish(
                    TaskIdentity.builder()
                            .conversationId(session.getConversationId())
                            .taskId(session.getTaskId()).build(),
                    status, outcome);
        } catch (RuntimeException e) {
            log.warn("工作记忆终态写入失败（任务继续）: {}", e.getMessage());
        }
    }

    private void saveShortTermTurn(MemorySession session, TaskOutcome outcome,
                                   String finalResult, TaskStatus status) {
        var now = System.currentTimeMillis();
        try {
            var messages = new ArrayList<SessionState.RecentMessage>();
            messages.add(SessionState.RecentMessage.builder()
                    .role(MessageRole.USER).text(session.getUserText())
                    .taskId(session.getTaskId()).at(now).build());
            if (StrUtil.isNotBlank(finalResult)) {
                messages.add(SessionState.RecentMessage.builder()
                        .role(MessageRole.ASSISTANT).text(finalResult)
                        .taskId(session.getTaskId()).at(now).build());
            }
            sessionMemoryService.addTurn(session.getConversationId(),
                    messages.toArray(new SessionState.RecentMessage[0]));
        } catch (RuntimeException e) {
            log.warn("短期记忆写入失败（任务继续）: {}", e.getMessage());
        }
        try {
            sessionMemoryService.mergeTaskOutcome(session.getConversationId(), TaskSummary.builder()
                    .taskId(session.getTaskId())
                    .goal(session.getUserText())
                    .status(status)
                    .summary(StrUtil.maxLength(finalResult, 500))
                    .artifactRefs(outcome.getArtifactRefs() == null ? List.of()
                            : outcome.getArtifactRefs().stream()
                            .map(EvidenceRef::getRef).toList())
                    .endedAt(now)
                    .build());
        } catch (RuntimeException e) {
            log.warn("会话任务引用写入失败（任务继续）: {}", e.getMessage());
        }
    }

    private void promote(MemorySession session, TaskOutcome outcome, TaskState merged) {
        try {
            var sessionState = session.getSessionState() == null
                    ? SessionState.builder().conversationId(session.getConversationId()).build()
                    : session.getSessionState();
            var result = promotionService.promote(outcome, merged, sessionState);
            for (var item : result.getItems()) {
                var candidate = item.getCandidate();
                var decision = item.getDecision();
                if (candidate == null || decision == null) {
                    continue;
                }
                try {
                    if (decision.isAccepted()) {
                        if (candidate.getType() == MemoryType.PREFERENCE) {
                            preferenceService.apply(candidate, decision);
                        } else {
                            longTermMemoryService.apply(candidate, decision);
                        }
                    } else {
                        longTermMemoryService.auditRejection(candidate, decision);
                    }
                } catch (RuntimeException e) {
                    log.warn("记忆晋升落库失败（不影响主任务）: {}", e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("记忆晋升失败（不影响主任务）: {}", e.getMessage());
        }
    }

    private void ensureStableCaches(MemorySession session) {
        if (session.getPreferenceCache() == null) {
            session.setPreferenceCache(safePreferences(session));
        }
        if (session.getSemanticRecallCache() == null) {
            session.setSemanticRecallCache(safeRecall(session, MemoryType.SEMANTIC));
        }
        if (session.getEpisodicRecallCache() == null) {
            session.setEpisodicRecallCache(safeRecall(session, MemoryType.EPISODIC));
        }
    }

    private List<UserPreference> safePreferences(MemorySession session) {
        try {
            return preferenceService.load(session.getConversationId(), session.getUserId());
        } catch (RuntimeException e) {
            log.warn("用户偏好读取失败（本次为空）: {}", e.getMessage());
            return List.of();
        }
    }

    private List<RecallHit> safeRecall(MemorySession session, MemoryType type) {
        try {
            var result = longTermMemoryService.recall(RecallQuery.builder()
                    .query(session.getUserText())
                    .conversationId(session.getConversationId())
                    .types(List.of(type))
                    .build());
            return result == null ? List.of() : result.getHits();
        } catch (RuntimeException e) {
            log.warn("长期记忆召回失败（本次为空）: {}", e.getMessage());
            return List.of();
        }
    }

    private SessionState loadSession(String conversationId) {
        try {
            legacySessionMigrator.migrate(conversationId);
        } catch (RuntimeException e) {
            log.warn("旧会话迁移失败（继续）: {}", e.getMessage());
        }
        try {
            var state = sessionMemoryService.load(conversationId);
            return state == null ? SessionState.builder().conversationId(conversationId).build() : state;
        } catch (RuntimeException e) {
            log.warn("会话状态读取失败（本次为空）: {}", e.getMessage());
            return SessionState.builder().conversationId(conversationId).build();
        }
    }

    private ResumeView restore(SessionState sessionState, String conversationId) {
        if (sessionState != null && StrUtil.isNotBlank(sessionState.getUnfinishedTaskId())) {
            try {
                var view = workingMemoryService.restore(sessionState.getUnfinishedTaskId());
                if (view.isPresent()) {
                    return view.get();
                }
            } catch (RuntimeException e) {
                log.warn("工作记忆恢复视图读取失败（尝试旧断点）: {}", e.getMessage());
            }
        }
        try {
            return legacyCheckpointBridge.load(conversationId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("旧断点读取失败（本次无恢复视图）: {}", e.getMessage());
            return null;
        }
    }

    private static void addPartition(MemorySession session, String groupId) {
        if (StrUtil.isBlank(groupId) || session.getActivePartitions() == null) {
            return;
        }
        if (!session.getActivePartitions().contains(groupId)) {
            session.getActivePartitions().add(groupId);
        }
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=DefaultTaskMemoryCoordinatorTest test`

Expected: PASS（7 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinator.java src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinatorTest.java
git commit -m "feat(memory): 实现任务记忆生命周期协调器"
```

---

## Task 5: 客户端 userId 会话标识

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/message/WSSession.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/service/impl/WebSocketServiceImpl.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/message/WSSessionMemoryIdentityTest.java`

**Interfaces:**
- Produces: `WSSession.setUserId(String)` / `getUserId()`；非法/超长值按未传处理；`WebSocketServiceImpl` 从 `DialogMessageDTO.userId` 写入会话。
- Consumes: Task 1 的 `DialogMessageDTO.userId` / `MessageSession.getUserId`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/message/WSSessionMemoryIdentityTest.java`:

```java
package com.xtfcg.orchestraresearch.message;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WSSessionMemoryIdentityTest {

    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final WSSession session = new WSSession(messagingTemplate, () -> "session-1", "/queue/dialog");

    @Test
    void validUserIdIsKept() {
        session.setUserId("user-1");
        assertThat(session.getUserId()).isEqualTo("user-1");
    }

    @Test
    void blankOrInvalidUserIdFallsBackToNull() {
        session.setUserId("user-1");
        session.setUserId(" ");
        assertThat(session.getUserId()).isNull();

        session.setUserId("bad id!");
        assertThat(session.getUserId()).isNull();
    }

    @Test
    void conversationIdAndUserIdAreIndependent() {
        session.setConversationId("conv-1");
        session.setUserId("user-1");

        assertThat(session.getId()).isEqualTo("conv-1");
        assertThat(session.getUserId()).isEqualTo("user-1");
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=WSSessionMemoryIdentityTest test`

Expected: 编译失败，提示 `WSSession` 没有 `setUserId/getUserId`。

- [x] **Step 3: 扩展 WSSession**

Modify `src/main/java/com/xtfcg/orchestraresearch/message/WSSession.java`：

- 在 `private volatile String conversationId;` 之后加：

```java
    // 客户端可选用户标识（GLOBAL 偏好归属）：非法/空值按未传处理
    private volatile String userId;
```

- 在 `setConversationId` 方法之后加：

```java
    @Override
    public void setUserId(String userId) {
        var candidate = userId == null ? null : userId.trim();
        if (candidate == null || candidate.isEmpty()) {
            this.userId = null;
            return;
        }
        if (!VALID_CONVERSATION_ID.matcher(candidate).matches()) {
            log.warn("会话 {} 收到非法的 userId（长度 {}），按未传处理",
                    this.sessionIdProvicer.get(), candidate.length());
            this.userId = null;
            return;
        }
        this.userId = candidate;
    }

    @Override
    public String getUserId() {
        return this.userId;
    }
```

Modify `src/main/java/com/xtfcg/orchestraresearch/service/impl/WebSocketServiceImpl.java`，在 `wsSession.setConversationId(message.getConversationId());` 之后加：

```java
        // 客户端可带用户标识（GLOBAL 偏好归属）；非法/未传时由 WSSession 归一为 null
        wsSession.setUserId(message.getUserId());
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=WSSessionMemoryIdentityTest test`

Expected: PASS（3 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/message/WSSession.java src/main/java/com/xtfcg/orchestraresearch/service/impl/WebSocketServiceImpl.java src/test/java/com/xtfcg/orchestraresearch/message/WSSessionMemoryIdentityTest.java
git commit -m "feat(memory): 支持客户端 userId 会话标识"
```

---

## Task 6: ReActBaseAgent 统一记忆接线

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgentMemoryTest.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/PlannerNodeTest.java`

**Interfaces:**
- Produces:
  - `ReActBaseAgent.beginMemory(String task): MemorySession`（包内可见）
  - `ReActBaseAgent.injectMemoryContext(List<Message> inputList): void`（包内可见）
  - `ReActBaseAgent.finishMemory(): void`（包内可见）
  - `ReActBaseAgent.cancelMemory(String reason): void`（包内可见）
  - `ReActBaseAgent.onMemoryStepStarted(...)` / `onMemoryStepCompleted(PartitionWrite)`（protected，供 Planner）
- Consumes: Task 1-4 的 `TaskMemoryCoordinator` / `MemoryContextRenderer` / `ContextProperties`。

- [x] **Step 1: 重写 ReActBaseAgentMemoryTest**

Replace `src/test/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgentMemoryTest.java` with:

```java
package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ReActBaseAgentMemoryTest {

    private TaskMemoryCoordinator coordinator;
    private ContextProperties properties;
    private MessageSession messageSession;
    private TestReActAgent agent;

    @BeforeEach
    void setUp() {
        coordinator = mock(TaskMemoryCoordinator.class);
        properties = new ContextProperties();
        messageSession = mock(MessageSession.class);
        agent = new TestReActAgent(messageSession);
        ReflectionTestUtils.setField(agent, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(agent, "contextProperties", properties);
        agent.setDialogueMemoryEnabled(true);
    }

    private static ContextBundle bundle(String text) {
        return ContextBundle.builder().blocks(List.of(ContextBlock.builder()
                .section(ContextSection.RECENT_TURNS).content(text).build())).build();
    }

    private LinkedList<Message> initialInput() {
        var list = new LinkedList<Message>();
        agent.addInitInput(list, "当前任务");
        return list;
    }

    @Test
    void injectMemoryContextInsertsAfterFence() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("用户: 上一轮问题"));

        var list = initialInput();
        agent.injectMemoryContext(list);

        assertThat(list).hasSize(4);
        assertThat(list.get(2).getText()).isEqualTo(ReActBaseAgent.MEMORY_FENCE_START);
        assertThat(list.get(3)).isInstanceOf(SystemMessage.class);
        assertThat(list.get(3).getText()).contains("上一轮问题");
    }

    @Test
    void injectMemoryContextReplacesPreviousBlock() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        var list = initialInput();
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("旧记忆"));
        agent.injectMemoryContext(list);
        when(coordinator.assemble(any(), eq(6000))).thenReturn(bundle("新记忆"));
        agent.injectMemoryContext(list);

        assertThat(list).hasSize(4);
        assertThat(list.get(3).getText()).contains("新记忆").doesNotContain("旧记忆");
    }

    @Test
    void beginMemoryUsesConversationAndUserId() {
        when(messageSession.getId()).thenReturn("conv-1");
        when(messageSession.getUserId()).thenReturn("user-1");
        var session = MemorySession.builder().conversationId("conv-1").taskId("task-1").build();
        when(coordinator.begin("conv-1", "user-1", "任务")).thenReturn(session);

        assertThat(agent.beginMemory("任务")).isSameAs(session);
    }

    @Test
    void beginMemorySkipsWhenDisabledOrBlank() {
        agent.setDialogueMemoryEnabled(false);
        assertThat(agent.beginMemory("任务")).isNull();

        agent.setDialogueMemoryEnabled(true);
        when(messageSession.getId()).thenReturn(null);
        assertThat(agent.beginMemory("任务")).isNull();
        verifyNoInteractions(coordinator);
    }

    @Test
    void finishMemoryReportsSuccess() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());
        ReflectionTestUtils.setField(agent, "finalResult", "最终报告");

        agent.finishMemory();

        var captor = ArgumentCaptor.forClass(TaskOutcome.class);
        verify(coordinator).onTaskFinished(any(), captor.capture());
        assertThat(captor.getValue().getFinalResult()).isEqualTo("最终报告");
        assertThat(captor.getValue().getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(ReflectionTestUtils.getField(agent, "taskMemorySession")).isNull();
    }

    @Test
    void cancelMemoryReportsReason() {
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());

        agent.cancelMemory("用户取消");

        verify(coordinator).onTaskCancelled(any(), eq("用户取消"));
        assertThat(ReflectionTestUtils.getField(agent, "taskMemorySession")).isNull();
    }

    @Test
    void nullCoordinatorDoesNotBreak() {
        ReflectionTestUtils.setField(agent, "taskMemoryCoordinator", null);
        ReflectionTestUtils.setField(agent, "taskMemorySession",
                MemorySession.builder().conversationId("conv-1").taskId("task-1").build());

        var list = initialInput();
        agent.injectMemoryContext(list);
        agent.finishMemory();
        agent.cancelMemory("x");

        assertThat(list).hasSize(3);
    }

    static class TestReActAgent extends ReActBaseAgent {
        TestReActAgent(MessageSession session) {
            super(session);
        }

        @Override
        protected String getCurrentStatus() {
            return "status";
        }

        @Override
        protected void addInitInput(List<Message> inputList, String task) {
            inputList.add(new SystemMessage("system"));
            inputList.add(new UserMessage(task));
            inputList.add(new UserMessage(MEMORY_FENCE_START));
        }
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=ReActBaseAgentMemoryTest test`

Expected: 编译失败，提示 `ReActBaseAgent` 没有 `beginMemory` / `injectMemoryContext` / `finishMemory` / `cancelMemory`。

- [x] **Step 3: 改造 ReActBaseAgent**

Modify `src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java`：

- 删除 import `org.springframework.ai.chat.memory.ChatMemory` 与 `com.xtfcg.orchestraresearch.memory.ResearchMemoryService`。
- 增加 import：

```java
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
```

- 替换字段块：

```java
    @Resource(name = ModelConfig.MAIN_AGENT_MODEL_CONFIG)
    private ModelConfig.BaseModelConfig modelConfig;
    @Resource(name = "chatClient")
    private ChatClient chatClient;
    // 统一记忆入口（入口 Agent 启用；子 Agent 不启用，避免污染会话记忆）
    @Resource
    protected TaskMemoryCoordinator taskMemoryCoordinator;
    @Resource
    private ContextProperties contextProperties;
    protected MemorySession taskMemorySession;
    private SystemMessage memoryContextMessage;
    /** 记忆开关：仅入口 Agent（Planner）启用；子 Agent 与入口共用会话对象，开启会把子任务污染进对话历史 */
    private boolean dialogueMemoryEnabled;
```

- 把 `reActSolve(String task)` 替换为：

```java
    public String reActSolve(String task) {
        // 初始化当前步骤
        this.currentStep = 1;
        // 初始化动作列表
        this.initActionMap();
        // 统一记忆：开始任务（生成 taskId、根分区、恢复视图）
        this.taskMemorySession = this.beginMemory(task);
        this.memoryContextMessage = null;
        // 定义输入消息列表
        List<Message> inputList = new LinkedList<>();
        // 将当前任务加入到列表中
        this.addInitInput(inputList, task);
        // 首次装配记忆区（栅栏之后）
        this.injectMemoryContext(inputList);

        // 定义token计数器
        var tokenCount = new AtomicLong(0L);

        try {
            // 如果没有标记为停止，并且当前的步骤小于等于最大步骤，且未收到取消请求
            while (!this.agentStop && this.currentStep <= this.reActConfig.getMaxStep() && !this.sessionCancelled()) {
                this.buildCurrentParse(inputList);
                // 每次 LLM 调用前重装配：工作记忆随子任务执行变化
                this.injectMemoryContext(inputList);
                this.callingLLM(inputList, tokenCount);
                log.info("step:{},tokenCount:{}", this.currentStep, tokenCount.get());
                log.info("[{}👆]------------------", getClass().getSimpleName());
                this.currentStep++;
            }

            // 取消请求：循环在下一个轮次边界退出，抛取消信号由顶层收尾
            if (this.sessionCancelled()) {
                log.info("[{}] 收到取消请求，任务终止", getClass().getSimpleName());
                throw new TaskCancelledException();
            }

            // 最后一步检查（取消时不强制收尾——任务已被终止，不再发起新的 LLM 调用）
            if (this.currentStep >= this.reActConfig.getMaxStep() && !this.agentStop && !this.sessionCancelled()) {
                String text = """
                        注意，你的执行已达到最大步数限制，请立即使用done操作返回截至到目前的工作成果，
                        需要包含具体的内容，不允许任何省略，最后总结尚未完成的任务并对遇到的问题加以说明
                        """;
                inputList.add(new UserMessage(text));
                this.injectMemoryContext(inputList);
                this.callingLLM(inputList, tokenCount);
            }
            // 任务正常结束：统一保存短期记忆、工作记忆终态、晋升与审计
            this.finishMemory();
            return finalResult;
        } catch (TaskCancelledException e) {
            this.cancelMemory("用户取消");
            throw e;
        } catch (RuntimeException e) {
            this.cancelMemory("任务失败: " + e.getMessage());
            throw e;
        }
    }
```

- 删除旧方法 `injectDialogueHistory`、`saveDialogue`、`recordLongTermMemory`、`injectLongTermMemory`；保留 `memoryConversationId` 与 `sessionCancelled`。
- 在 `memoryConversationId` 之前加：

```java
    /**
     * 开始任务记忆（仅入口 Agent，conversationId 为空时跳过）。
     */
    MemorySession beginMemory(String task) {
        if (!dialogueMemoryEnabled || taskMemoryCoordinator == null || messageSession == null) {
            return null;
        }
        var conversationId = memoryConversationId();
        if (StrUtil.isBlank(conversationId)) {
            return null;
        }
        try {
            return taskMemoryCoordinator.begin(conversationId, messageSession.getUserId(), task);
        } catch (Exception e) {
            log.warn("任务记忆初始化失败（本次无记忆）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 装配并原位替换记忆区 SystemMessage（栅栏之后；TASK 区块不重复注入）。
     */
    void injectMemoryContext(List<Message> inputList) {
        if (taskMemorySession == null || taskMemoryCoordinator == null || inputList == null) {
            return;
        }
        try {
            var budget = contextProperties == null ? 0 : contextProperties.getTokenBudget();
            var bundle = taskMemoryCoordinator.assemble(taskMemorySession, budget);
            var text = MemoryContextRenderer.render(bundle);
            if (memoryContextMessage != null) {
                inputList.remove(memoryContextMessage);
                memoryContextMessage = null;
            }
            if (StrUtil.isBlank(text)) {
                return;
            }
            var message = new SystemMessage(text);
            inputList.add(memoryFenceInsertIndex(inputList), message);
            memoryContextMessage = message;
        } catch (Exception e) {
            log.warn("记忆上下文注入失败（本次无记忆区）: {}", e.getMessage());
        }
    }

    /**
     * 正常收尾：保存短期记忆、工作记忆终态、晋升与审计。
     */
    void finishMemory() {
        if (taskMemorySession == null || taskMemoryCoordinator == null) {
            taskMemorySession = null;
            memoryContextMessage = null;
            return;
        }
        try {
            taskMemoryCoordinator.onTaskFinished(taskMemorySession, TaskOutcome.builder()
                    .finalResult(finalResult)
                    .status(TaskStatus.SUCCEEDED)
                    .build());
        } catch (Exception e) {
            log.warn("任务记忆收尾失败（不影响结果）: {}", e.getMessage());
        } finally {
            taskMemorySession = null;
            memoryContextMessage = null;
        }
    }

    /**
     * 取消/失败收尾：只写终态与未完成标记，不晋升、不写对话轮次。
     */
    void cancelMemory(String reason) {
        if (taskMemorySession == null || taskMemoryCoordinator == null) {
            taskMemorySession = null;
            memoryContextMessage = null;
            return;
        }
        try {
            taskMemoryCoordinator.onTaskCancelled(taskMemorySession, reason);
        } catch (Exception e) {
            log.warn("任务记忆取消收尾失败（不影响结果）: {}", e.getMessage());
        } finally {
            taskMemorySession = null;
            memoryContextMessage = null;
        }
    }

    protected void onMemoryStepStarted(String groupId, String batchId, int ordinal,
                                       int round, String writer, String taskText) {
        if (taskMemorySession == null || taskMemoryCoordinator == null) {
            return;
        }
        try {
            taskMemoryCoordinator.onStepStarted(taskMemorySession, groupId, batchId,
                    ordinal, round, writer, taskText);
        } catch (Exception e) {
            log.warn("工作记忆步骤初始化失败（任务继续）: {}", e.getMessage());
        }
    }

    protected void onMemoryStepCompleted(PartitionWrite write) {
        if (taskMemorySession == null || taskMemoryCoordinator == null || write == null) {
            return;
        }
        try {
            taskMemoryCoordinator.onStepCompleted(taskMemorySession, write);
        } catch (Exception e) {
            log.warn("工作记忆步骤写入失败（任务继续）: {}", e.getMessage());
        }
    }

    private static int memoryFenceInsertIndex(List<Message> inputList) {
        int index = inputList.size();
        for (int i = 0; i < inputList.size(); i++) {
            if (StrUtil.equals(inputList.get(i).getText(), MEMORY_FENCE_START)) {
                index = i + 1;
            }
        }
        return index;
    }
```

- [x] **Step 4: 更新 PlannerNodeTest 的栅栏测试**

在 `src/test/java/com/xtfcg/orchestraresearch/PlannerNodeTest.java` 中，把旧方法 `historyIsInjectedInsideMemoryFence` 整体替换为：

```java
    @Test
    void memoryContextIsInjectedInsideMemoryFence() throws Exception {
        PlannerNode node = (PlannerNode) applicationContext.getBean("planningAgent", sessionWithId("conv-fence"));
        TaskMemoryCoordinator coordinator = mock(TaskMemoryCoordinator.class);
        var bundle = ContextBundle.builder().blocks(List.of(ContextBlock.builder()
                .section(ContextSection.RECENT_TURNS)
                .content("用户: 上一轮问题\n助手: 上一轮结果")
                .build())).build();
        when(coordinator.assemble(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt())).thenReturn(bundle);
        ReflectionTestUtils.setField(node, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(node, "contextProperties", new ContextProperties());
        ReflectionTestUtils.setField(node, "taskMemorySession", MemorySession.builder()
                .conversationId("conv-fence").taskId("task-1").userText("总结刚才的报告").build());

        List<Message> inputList = new LinkedList<>();
        Method addInitInput = PlannerNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        addInitInput.setAccessible(true);
        addInitInput.invoke(node, inputList, "总结刚才的报告");
        Method inject = ReActBaseAgent.class.getDeclaredMethod("injectMemoryContext", List.class);
        inject.setAccessible(true);
        inject.invoke(node, inputList);

        assertEquals(4, inputList.size());
        assertTrue(inputList.get(1).getText().contains("总结刚才的报告"));
        assertEquals(ReActBaseAgent.MEMORY_FENCE_START, inputList.get(2).getText());
        assertInstanceOf(SystemMessage.class, inputList.get(3));
        assertTrue(inputList.get(3).getText().contains("上一轮问题"));
    }
```

并在测试类 import 区补：

```java
import com.xtfcg.orchestraresearch.memory.api.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.ContextSection;
import com.xtfcg.orchestraresearch.memory.api.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
```

删除不再需要的 `org.springframework.ai.chat.memory.ChatMemory` / `AssistantMessage` / `when` import（若仍被其他测试使用则保留）。

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=ReActBaseAgentMemoryTest,PlannerNodeTest test`

Expected: PASS（ReActBaseAgentMemoryTest 7 个 + PlannerNodeTest 现有用例；旧 checkpoint 用例仍通过，因为 Task 7 才移除）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgent.java src/test/java/com/xtfcg/orchestraresearch/agent/ReActBaseAgentMemoryTest.java src/test/java/com/xtfcg/orchestraresearch/PlannerNodeTest.java
git commit -m "feat(memory): 接入统一记忆生命周期与上下文注入"
```

---

## Task 7: Planner 工作记忆分区与 done 守卫接线

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/node/PlannerNode.java`
- Create: `src/test/java/com/xtfcg/orchestraresearch/agent/node/PlannerMemoryWiringTest.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/PlannerNodeTest.java`

**Interfaces:**
- Produces:
  - `SubTaskNode.ordinal` / `status`
  - `PlannerNode.generateNext` 调用 `onMemoryStepStarted`
  - `PlannerNode.executePendingSubTasks` 每批执行后调用 `onMemoryStepCompleted`
  - `PlannerNode.initActionMap` 把 `done` 动作接到带守卫的 `done(Map)`
- Consumes: Task 6 的 `onMemoryStepStarted/onMemoryStepCompleted`、`MemorySession`、`PartialTaskState`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/agent/node/PlannerMemoryWiringTest.java`:

```java
package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PlannerMemoryWiringTest {

    static class CapturingSession implements MessageSession {
        final List<DialogMessageDTO> sent = new ArrayList<>();

        @Override
        public String getId() {
            return "conv-1";
        }

        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return null;
        }

        @Override
        public void sendMessage(String msg) {
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
            sent.add(messageDTO);
        }
    }

    static class TestPlanner extends PlannerNode {
        TestPlanner(MessageSession session) {
            super(session);
        }

        @Override
        protected void executeNode(SubTaskNode node) {
            node.setResult("result-of-" + node.getSubTask());
            node.setStatus(PlanItemStatus.DONE);
        }
    }

    private TaskMemoryCoordinator coordinator;
    private MemorySession memorySession;
    private TestPlanner planner;

    @BeforeEach
    void setUp() {
        coordinator = mock(TaskMemoryCoordinator.class);
        memorySession = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1")
                .activePartitions(new ArrayList<>()).build();
        planner = new TestPlanner(new CapturingSession());
        ReflectionTestUtils.setField(planner, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(planner, "taskMemorySession", memorySession);
        ReflectionTestUtils.setField(planner, "parallelEnabled", true);
        ReflectionTestUtils.setField(planner, "maxBatch", 3);
    }

    @Test
    void generateNextStartsWorkingPartition() {
        planner.generateNext("researcherAgent", "采集", 4, "g1");

        verify(coordinator).onStepStarted(eq(memorySession), eq("g1#0"), eq("g1"), eq(0),
                eq(1), eq("researcherAgent"), eq("采集"));
    }

    @Test
    void completedBatchWritesPlanAndToolResult() {
        planner.generateNext("researcherAgent", "采集", 4, "g1");
        planner.executePendingSubTasks();

        var captor = ArgumentCaptor.forClass(PartitionWrite.class);
        verify(coordinator, times(2)).onStepCompleted(eq(memorySession), captor.capture());
        var writes = captor.getAllValues();
        assertThat(writes).hasSize(2);
        assertThat(writes.get(0).getSeq()).isEqualTo(2);
        assertThat(writes.get(0).getPartial().getPlanUpsert().get(0).getStatus())
                .isEqualTo(PlanItemStatus.PENDING);

        var write = writes.get(1);
        assertThat(write.getTaskId()).isEqualTo("task-1");
        assertThat(write.getGroupId()).isEqualTo("g1#0");
        assertThat(write.getSeq()).isEqualTo(3);
        assertThat(write.getPartial().getPlanUpsert()).hasSize(1);
        assertThat(write.getPartial().getPlanUpsert().get(0).getStatus()).isEqualTo(PlanItemStatus.DONE);
        assertThat(write.getPartial().getToolResultsAdd().get(0).getSummary())
                .contains("result-of-采集");
    }

    @Test
    void failedNodeWritesFailedPlanStatus() {
        var failed = new TestPlanner(new CapturingSession()) {
            @Override
            protected void executeNode(SubTaskNode node) {
                node.setResult("子任务执行失败: boom");
                node.setStatus(PlanItemStatus.FAILED);
            }
        };
        ReflectionTestUtils.setField(failed, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(failed, "taskMemorySession", memorySession);

        failed.generateNext("analystAgent", "分析", 4, null);
        failed.executePendingSubTasks();

        var captor = ArgumentCaptor.forClass(PartitionWrite.class);
        verify(coordinator, times(2)).onStepCompleted(eq(memorySession), captor.capture());
        assertThat(captor.getAllValues().get(1).getPartial().getPlanUpsert().get(0).getStatus())
                .isEqualTo(PlanItemStatus.FAILED);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=PlannerMemoryWiringTest test`

Expected: 编译失败，提示 `SubTaskNode` 没有 `setStatus`，或 `onStepStarted` 未被调用。

- [x] **Step 3: 改造 PlannerNode**

Modify `src/main/java/com/xtfcg/orchestraresearch/agent/node/PlannerNode.java`：

- 删除 import `com.xtfcg.orchestraresearch.memory.TaskCheckpoint`、`...TaskCheckpointStore`（`SystemMessage` 仍被 `addInitInput` 使用，保留）。
- 增加 import：

```java
import com.xtfcg.orchestraresearch.memory.api.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
```

- 删除字段：

```java
    @Resource
    private TaskCheckpointStore taskCheckpointStore;
```

- 删除方法 `saveCheckpoint`、`injectTaskCheckpoint`、`buildCheckpointText`，以及 `addInitInput` 中的 `this.injectTaskCheckpoint(inputList);`。
- 在 `initActionMap` 上新增 override：

```java
    @Override
    protected void initActionMap() {
        super.initActionMap();
        // 接线带守卫的 done(Map)：base 的 done(String) 不知道子任务链，会让未执行节点被跳过
        this.actionRegistry.put("done", params -> this.done(params));
    }
```

- `executePendingSubTasks` 中，删除 `this.saveCheckpoint(false);`，并在返回前加：

```java
        for (var node : batch) {
            this.onMemoryStepCompleted(this.buildPartitionWrite(node));
        }
```

- `generateNext` 中，把 `SubTaskNode.builder()` 补上：

```java
                .status(PlanItemStatus.PENDING)
                .ordinal(ordinal)
```

并在 `this.subTaskChain.add(subTaskNode);` 之后加：

```java
        this.onMemoryStepStarted(partitionGroupId, batchId, ordinal, this.currentStep, agent, subTask);
        // 计划骨架先落 PENDING 项：任务中断/重启后可恢复出完整子任务链
        this.onMemoryStepCompleted(this.buildPlannedWrite(subTaskNode));
```

- `executeNode` 中，在 `node.setResult(result);` 之后加：

```java
            node.setStatus(resultStatus(result));
```

并在三个失败/取消返回分支同步设置状态：

```java
            if (agentType == null) {
                node.setResult("未知Agent: " + node.getAgent());
                node.setStatus(PlanItemStatus.FAILED);
                return;
            }
            if (ObjectUtil.isEmpty(agentFunction)) {
                node.setResult("Agent未注册: " + node.getAgent());
                node.setStatus(PlanItemStatus.FAILED);
                return;
            }
```

```java
        } catch (TaskCancelledException e) {
            log.info("子任务已取消:{}", node.getSubTask());
            node.setResult("已取消");
            node.setStatus(PlanItemStatus.CANCELLED);
        } catch (Exception e) {
            log.error("子任务执行失败:{}", node.getSubTask(), e);
            node.setResult("子任务执行失败: " + e.getMessage());
            node.setStatus(PlanItemStatus.FAILED);
        }
```

- 在 `done(Map)` 中删除 `this.saveCheckpoint(true);`。
- 在 `done(Map)` 之后加：

```java
    private static PlanItemStatus resultStatus(String result) {
        if ("已取消".equals(result)) {
            return PlanItemStatus.CANCELLED;
        }
        if (StrUtil.isBlank(result) || result.startsWith("未知Agent")
                || result.startsWith("Agent未注册") || result.startsWith("子任务执行失败")) {
            return PlanItemStatus.FAILED;
        }
        return PlanItemStatus.DONE;
    }

    private PartitionWrite buildPlannedWrite(SubTaskNode node) {
        if (this.taskMemorySession == null || node == null) {
            return null;
        }
        var item = TaskState.PlanItem.builder()
                .id(node.getPartitionGroupId())
                .agent(node.getAgent())
                .description(node.getSubTask())
                .status(PlanItemStatus.PENDING)
                .round(node.getRound() == null ? 0 : node.getRound())
                .ordinal(node.getOrdinal())
                .maxStep(node.getMaxStep())
                .groupId(node.getPartitionGroupId())
                .build();
        return PartitionWrite.builder()
                .writeId(java.util.UUID.randomUUID().toString())
                .taskId(this.taskMemorySession.getTaskId())
                .groupId(node.getPartitionGroupId())
                .seq(2L)
                .partial(PartialTaskState.builder().planUpsert(List.of(item)).build())
                .observedAt(System.currentTimeMillis())
                .build();
    }

    private PartitionWrite buildPartitionWrite(SubTaskNode node) {
        if (this.taskMemorySession == null || node == null) {
            return null;
        }
        var now = System.currentTimeMillis();
        var status = node.getStatus() == null ? PlanItemStatus.PENDING : node.getStatus();
        var summary = StrUtil.truncateUtf8(StrUtil.nullToEmpty(node.getResult()), 500);
        var item = TaskState.PlanItem.builder()
                .id(node.getPartitionGroupId())
                .agent(node.getAgent())
                .description(node.getSubTask())
                .status(status)
                .round(node.getRound() == null ? 0 : node.getRound())
                .ordinal(node.getOrdinal())
                .maxStep(node.getMaxStep())
                .groupId(node.getPartitionGroupId())
                .build();
        var tool = TaskState.ToolResultRef.builder()
                .stepId(node.getPartitionGroupId())
                .tool(node.getAgent())
                .status(status == PlanItemStatus.DONE ? "SUCCESS" : status.name())
                .summary(summary)
                .observedAt(now)
                .build();
        return PartitionWrite.builder()
                .writeId(java.util.UUID.randomUUID().toString())
                .taskId(this.taskMemorySession.getTaskId())
                .groupId(node.getPartitionGroupId())
                .seq(3L)
                .partial(PartialTaskState.builder()
                        .planUpsert(List.of(item))
                        .toolResultsAdd(List.of(tool))
                        .rollingSummary(summary)
                        .build())
                .observedAt(now)
                .build();
    }
```

- `SubTaskNode` 增加字段：

```java
        // 任务内派发序号：与 round 一起参与合并排序
        private int ordinal;
        // 子任务执行状态：供工作记忆计划项与恢复视图使用
        private PlanItemStatus status = PlanItemStatus.PENDING;
```

- [x] **Step 4: 更新 PlannerNodeTest**

在 `src/test/java/com/xtfcg/orchestraresearch/PlannerNodeTest.java`：

- 删除以下旧断点测试方法及其辅助方法：

```text
subTaskExecutionPersistsCheckpoint
pendingCheckpointIsInjectedAfterFence
finishedCheckpointIsNotInjected
noCheckpointInjectsNothing
checkpointSkippedWhenNoConversationId
readSubTaskChain
setExecutedIndex
executeNodeMethod
planAndExecute
```

- 删除 import `TaskCheckpoint`、`TaskCheckpointStore`、`ChatMemory`、`AssistantMessage`（若已无引用）。
- 把测试辅助方法 `initActionMap(PlannerNode node)` 的反射目标从 `ReActBaseAgent.class` 改为 `PlannerNode.class`，确保调用到新的 `initActionMap` override（否则 done 守卫测试仍走 base 注册）：

```java
    private void initActionMap(PlannerNode node) {
        try {
            Method init = PlannerNode.class.getDeclaredMethod("initActionMap");
            init.setAccessible(true);
            init.invoke(node);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
```

- 新增测试：

```java
    @Test
    void doneGuardIsWiredThroughActionRegistry() throws Exception {
        PlannerNode node = newPlannerNode();
        var registry = actionRegistry(node);
        var params = new HashMap<String, Object>();
        params.put("agent", "researcherAgent");
        params.put("subTask", "未执行任务");
        params.put("maxStep", 4);
        registry.get("generateNext").apply(params);

        var result = registry.get("done").apply(Map.of("success", true, "text", "规划完成"));

        assertTrue(result.contains("尚未执行"), "done 必须被守卫拦截");
        Field finalResultField = ReActBaseAgent.class.getDeclaredField("finalResult");
        finalResultField.setAccessible(true);
        assertNull(finalResultField.get(node), "未执行子任务时不得结束");
    }
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=PlannerMemoryWiringTest,PlannerNodeTest,PlannerParallelExecutionTest test`

Expected: PASS（PlannerMemoryWiringTest 3 个 + PlannerNodeTest / PlannerParallelExecutionTest 现有用例）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/agent/node/PlannerNode.java src/test/java/com/xtfcg/orchestraresearch/agent/node/PlannerMemoryWiringTest.java src/test/java/com/xtfcg/orchestraresearch/PlannerNodeTest.java
git commit -m "feat(memory): 接入工作记忆分区与任务收尾"
```

---

## Task 8: 退役旧记忆运行时并同步 README

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/config/AiConfig.java`
- Modify: `src/main/resources/application.yaml`
- Modify: `README.md`
- Test: 现有 `ConsolidatingChatMemoryTest` / `ResearchMemoryServiceTest` 保持通过（类保留，不再由 Agent 使用）

**Interfaces:**
- Consumes: Task 5-7 已把 Agent/Planner 切到 `TaskMemoryCoordinator`。
- Produces: 移除 `ChatMemory` / `ChatMemoryRepository` Bean；README 反映三层记忆与 userId 契约。

- [x] **Step 1: 删除 AiConfig 中旧记忆 Bean 并清理死配置**

Modify `src/main/java/com/xtfcg/orchestraresearch/config/AiConfig.java`：

- 删除 import：

```java
import com.xtfcg.orchestraresearch.memory.ConsolidatingChatMemory;
import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.RedisChatMemoryRepository;
import com.xtfcg.orchestraresearch.memory.ResearchMemoryService;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
```

- 删除四个 `@Value` 字段（`maxTokens/keepTokens/minSummaryTokens/consolidateEnabled`）。
- 删除 `chatMemoryRepository()` 与 `chatMemory(...)` 两个 `@Bean` 方法。
- 保留 `chatClient` / `planChatClient` / `loggerAdvisor`。

Modify `src/main/resources/application.yaml`，删除 `xtfcg.ai.memory` 下已无人读取的四个旧键及旧注释：

```yaml
      # 短期记忆改为预算制（ConsolidatingChatMemory）：按 token 估算控制上限，
      # 超预算把最旧一段摘要压缩（MemorySummarizer）；被摘要的消息同步沉淀长期研究记忆
      max-tokens: 6000
      keep-tokens: 2000
      min-summary-tokens: 500
      consolidate-enabled: true
```

保留 `working / session / promotion / long-term / preference / context` 块；把 `long-term.top-k` 的注释改为：

```yaml
        top-k: 3                # 旧 ResearchMemoryService 使用；已无 Agent 调用，Stage 7 清理
```

- [x] **Step 2: 更新 README 记忆章节与客户端契约**

In `README.md`：

- 把「短期记忆（预算制）」与「长期研究记忆」两个架构 bullet 替换为：

```markdown
- **统一短期记忆**：会话状态存 `MEM:SESSION:{conversationId}`，保留最近 20 条用户/助手原文，滚动摘要与原文并存；超预算摘要失败进有界 overflow，下轮重试。
- **统一长期记忆**：任务正常结束后经晋升/准入写入 `memory_record`（语义/情景/审计单表）；规划前按任务语义召回，命中注入记忆栅栏之后。旧 `research_memory` 首次启动一次性迁入 `EPISODIC` 行。
- **上下文装配**：每次 LLM 调用按固定顺序装配 `TASK → USER_PREFERENCES → RESUME_VIEW → WORKING_STATE → SESSION_SUMMARY → LONG_TERM_SEMANTIC → LONG_TERM_EPISODIC → RECENT_TURNS`；偏好固定注入，TASK 与偏好不因预算省略。
```

- 把「记忆模块（三层）」小节中短期/长期两段替换为：

```markdown
**短期记忆**（`memory.shortterm`）：`MEM:SESSION:{conversationId}` 保存 `recentMessages`（20 条）、`rollingSummary`、`overflowMessages` 与 `taskRefs`；`SessionWindowReducer` 只决定淘汰哪些原文，`SessionSummaryConsolidator` 合并摘要，失败不丢消息。旧 `CHAT:*` 首次读取时由 `LegacySessionMigrator` 迁移用户/助手原文。

**长期记忆**（`memory.longterm` + `memory.storage`）：`memory_record` 单表承载语义/情景/审计，`user_preference` 非向量表承载偏好；`SemanticConflictResolver` 按来源可信度 → 置信度 → 观察时间裁决；成功任务由 `DefaultTaskMemoryCoordinator` 消费 `PromotionService` 的 accepted 候选，拒绝候选写 `REJECT` 审计。旧 `research_memory` 迁入 `task_id='legacy:{id}'` 的 `EPISODIC` 行。

**上下文装配**（`memory.context` + `memory.lifecycle`）：`TaskMemoryCoordinator` 负责 `begin/onStepStarted/onStepCompleted/onTaskFinished/onTaskCancelled`；`ContextAssembler` 只读装配区块，`MemoryContextRenderer` 把除 TASK 外的区块渲染成一条 SystemMessage，放在记忆栅栏之后；每次 LLM 调用前原位刷新。
```

- 更新核心模块树中的 memory 行：

```markdown
├── memory/         # 记忆模块：api / config / working / shortterm / longterm / promotion
│                   # context / lifecycle / storage（短期窗口、长期记忆、上下文装配、旧键迁移）
```

- 更新「记忆模块（三层）」小节开头的层次图：

```markdown
长期记忆（pgvector memory_record + user_preference，跨会话）
  ↑ 任务成功晋升/准入                ↓ 规划前召回注入
短期记忆（Redis MEM:SESSION:*，会话内）
  ↑ 每轮存 [用户输入, 最终结果]      ↓ 任务开始时装配到记忆栅栏之后
工作记忆（Redis MEM:WORKING:*，当前任务分区）
```

- 更新「任务断点续跑」小节的断点/续跑/关闭/局限条目：

```markdown
- **断点写入**（`MEM:WORKING:{taskId}:{groupId}`，TTL `working.partition-ttl-hours` 默认 24h）：Planner 每个子任务先写 `PENDING` 计划项，执行后写 `DONE/FAILED/CANCELLED` 与工具结果摘要；任务正常结束写终态分区，取消/失败保留分区供续跑。
- **续跑注入**：新任务开始时由 `TaskMemoryCoordinator.begin` 读取 `SessionState.unfinishedTaskId`，`WorkingMemoryService.restore` 派生 `ResumeView`，经 `ContextAssembler` 注入到记忆栅栏之后；是否接续由模型按用户消息语义决定，已完成子任务不重跑。旧 `CHECKPOINT:{conversationId}` 由 `LegacyCheckpointBridge` 只读兼容一个版本。
- **5xx 退避重试**：网关瞬时错误（500/502/503/504/Internal Server Error…）与限流共用退避路径但上限更小——1 次初始 + `xtfcg.ai.llm.retry.transient-max-attempts`（默认 2）次重试；限流仍为 6 次尝试。4xx/参数类错误不重试（避免掩盖真实故障）。
- **关闭/降级**：Redis 故障时分区读写自动降级，不影响任务本身；旧 `CHECKPOINT` 兼容读取受 `xtfcg.ai.checkpoint.enabled` 控制。
- **局限**：分区摘要的单个子任务结果截断保存（500 字/条）；分区 TTL 过期或任务正常收尾后不再作为续跑来源。
```

- 把「已知约束」中旧 Redis / 长期记忆两条替换为：

```markdown
- **Redis 依赖**：短期记忆（键 `MEM:SESSION:{conversationId}`，用户轮次粒度，存用户输入+最终结果）与工作记忆分区（`MEM:WORKING:*`）需要 Redis 在线；未启动时记忆退化为空，任务继续。记忆仅在入口 Agent（Planner）读写，子 Agent 不落记忆，避免子任务污染对话历史。压缩触发的摘要走 plan-model（一次额外 LLM 调用，仅超预算时发生）。
- **长期记忆依赖 pgvector**：`memory_record` 与 `user_preference` 由启动期 DDL 幂等创建；库不可用时长期记忆整体降级为"不写不读"，短期/工作记忆不受影响。情景记忆与审计按 `long-term.episodic-retention-days` / `audit-retention-days` 清理，清理动作写 `PURGE` 审计。旧 `research_memory` 只读迁移一个版本，新写入只走 `memory_record`。
```

- 在「已知约束」的 `conversationId` 条目后补：

```markdown
- **userId 可选**：入站消息可带 `{"userId":"user-1"}`（字母/数字/下划线/连字符、≤128）；非法或未传按无 userId 处理。GLOBAL 偏好**读取**优先 `userId`，否则 `default-owner`，未配置回退 `conversationId`；写入归属仍按 `default-owner` / `originConversationId`（Stage 7 切换 userId 写入）。
```

- 把「测试」行改为：

```markdown
mvn test   # 各阶段定向测试；记忆模块 Stage 1-6 见 docs/superpowers/plans/
```

- [x] **Step 3: 运行回归**

Run: `mvn -q -Dtest=ConsolidatingChatMemoryTest,ResearchMemoryServiceTest,MigrationCheckTest test`

Expected: PASS（旧类保留，Spring 上下文不再创建 `ChatMemory` Bean 也能启动）。

- [x] **Step 4: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/config/AiConfig.java src/main/resources/application.yaml README.md
git commit -m "refactor(memory): 退役旧记忆运行时并同步文档"
```

---

## Final Verification

- [x] `mvn -q -DskipTests compile` → BUILD SUCCESS。
- [x] 运行 Stage 6 定向测试：

```bash
mvn -q -Dtest=ContextContractJsonTest,ContextPropertiesTest,DefaultContextAssemblerTest,MemoryContextRendererTest,LegacyCheckpointBridgeTest,LegacySessionMigratorTest,LongTermMemoryStoreLegacyMigrationTest,DefaultTaskMemoryCoordinatorTest,WSSessionMemoryIdentityTest,ReActBaseAgentMemoryTest,PlannerMemoryWiringTest,PlannerNodeTest,PlannerParallelExecutionTest,ConsolidatingChatMemoryTest,ResearchMemoryServiceTest,MigrationCheckTest test
```

Expected: 全部 PASS。

- [x] 运行受影响的 Stage 5 存储回归：

```bash
mvn -q -Dtest=LongTermMemoryStoreWriteTest,LongTermMemoryStoreReadTest,LongTermMemoryStoreCleanupTest,PreferenceStoreTest test
```

Expected: 全部 PASS（`initSchema` 新增迁移调用不影响原用例）。

- [x] `git status --short` → 只包含本阶段新增/修改文件，无意外改动。
- [x] 检查 Agent 不再依赖旧运行时：

```bash
grep -r "ResearchMemoryService\|ConsolidatingChatMemory\|ChatMemory\|TaskCheckpointStore" src/main/java/com/xtfcg/orchestraresearch/agent || echo none
```

Expected: `none`。

- [x] 检查 Agent 只依赖 `memory.api`：

```bash
grep -r "memory\.longterm\|memory\.storage\|memory\.promotion" src/main/java/com/xtfcg/orchestraresearch/agent || echo none
```

Expected: `none`（`TaskMemoryCoordinator` / `ContextProperties` / `MemoryContextRenderer` 均在 api/config，允许）。

- [x] 检查旧键读写边界：

```bash
grep -rn "CHAT:" src/main/java | grep -v "RedisChatMemoryRepository\|LegacySessionMigrator"
grep -rn "CHECKPOINT:" src/main/java | grep -v "TaskCheckpointStore\|LegacyCheckpointBridge"
grep -rn "research_memory" src/main/java | grep -v "ResearchMemoryStore\|PgVectorRepository\|LongTermMemoryStore"
```

Expected: 三条命令均无输出（旧键只出现在兼容/迁移类中）。

- [x] 检查上下文区块顺序：`DefaultContextAssemblerTest.assemblesFixedSectionOrderWithPreferencesAndLongTerm` 通过，且断言顺序为 `TASK → USER_PREFERENCES → WORKING_STATE → SESSION_SUMMARY → LONG_TERM_SEMANTIC → LONG_TERM_EPISODIC → RECENT_TURNS`。
- [x] 检查偏好固定注入：预算为 1 时 `TASK` 与 `USER_PREFERENCES` 仍存在，其余区块进入 `omittedSections`。
- [x] 检查任务收尾幂等：`DefaultTaskMemoryCoordinatorTest.taskFinishedWritesShortTermAndPromotesAccepted` 第二次调用不会再晋升。
- [x] 检查取消不晋升：`DefaultTaskMemoryCoordinatorTest.taskCancelledSkipsPromotionAndMarksUnfinished` 通过。
- [x] 检查旧断点只读：`LegacyCheckpointBridgeTest` 通过，Planner 不再写 `CHECKPOINT:*`。
- [x] README 已更新短期/长期/上下文装配与 `userId` 契约。



