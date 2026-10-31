# 记忆模块 v2 第三阶段（短期记忆）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 实现 `SessionState` 的 Redis 持久化、最近 20 条原文窗口与滚动摘要并存、摘要失败有界 overflow 重试，以及会话任务引用与清理。

**Architecture:** 每个会话一个 Redis 键 `MEM:SESSION:{conversationId}`，存 `SessionState` JSON（滑动 TTL）。`SessionWindowReducer` 是纯函数，只决定窗口保留/淘汰哪些消息；`SessionSummaryConsolidator` 负责把淘汰消息交给 `MemorySummarizer` 合并进滚动摘要，失败则留在有界 `overflowMessages`，下一轮重试，超限时转固定格式摘录（不调用 LLM）。`DefaultSessionMemoryService` 负责编排、时间戳、任务引用与清理。本阶段不接线 Agent。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Spring Data Redis · Lombok · Hutool JSON · JUnit 5 · Mockito · AssertJ

**执行状态：** Stage 3 已完成（2026-10-31），6 个 Task 全部提交；定向测试 30 个用例 + 上下文回归 2 个用例通过。

## Global Constraints

- Java 17；Spring Boot 3.5.14；Spring AI 1.1.2；沿用 Stage 1/2 已提交的 `memory.api` 契约。
- 会话键：`MEM:SESSION:{conversationId}`；JSON 用 Hutool `JSONUtil`；时间戳统一 epoch millis。
- 窗口与摘要**并存**：`recentMessages` 固定保留最近 `window-size` 条原文；`rollingSummary` 只覆盖被淘汰部分，不替代窗口。
- 摘要失败**不丢消息**：淘汰消息进入有界 `overflowMessages`（默认 40），下一轮 `addTurn` 重试；超限时最早的消息转固定格式摘录（不调用 LLM），不得静默丢弃。
- 存储故障只降级，不向调用方抛出存储异常。
- 本阶段不接线 Agent、不改 `ConsolidatingChatMemory` / `RedisChatMemoryRepository` / `ReActBaseAgent` 的运行时行为；旧 `CHAT:*` 迁移留到 Stage 6。
- 注释与提交信息只写核心解释（项目既有偏好）。
- 只跑受影响的测试，不跑全量 `mvn test`。
- 工作目录：`D:\springcloud-demo\OrchestraResearch`；命令使用 Git Bash 语法。

## 本阶段前置契约对齐

设计稿 §6.2 的 `SessionState` 没有承载"摘要失败待重试原文"的字段，但 §8.3 要求 overflow 跨轮持久化。本阶段先在 `SessionState` 增加 `overflowMessages`（内部重试缓冲，不参与上下文注入），并同步修改设计稿。与 Stage 2 的 `PlanItem.maxStep/groupId` 对齐同理：先改契约文档，再写代码。

## 本阶段不做

- Agent 接线、`ContextAssembler`、记忆栅栏（Stage 6）。
- 旧 `CHAT:*` → `MEM:SESSION` 只读迁移（Stage 6 切换运行时前实施）。
- 长期记忆、偏好、晋升（Stage 4/5）。
- `cleanup()` 只清理会话键；`CleanupReport` 的其余计数留给后续阶段填充。

## 后续阶段（不在本计划内）

| 阶段 | 交付物 | 依赖 |
|---|---|---|
| 4 | 晋升：候选提取、准入规则（含偏好）、六类演示场景 | Stage 1、2、3 |
| 5 | 长期记忆：`memory_record` 单表、`user_preference` 表、冲突裁决、审计、删除 | Stage 1、4 |
| 6 | 上下文装配与 Agent 接线：固定段顺序、偏好固定注入、记忆栅栏、`CHAT:*` 只读迁移 | Stage 2-5 |
| 7 | 调试 REST、演示接口与测试 | Stage 2-6 |

---

## Task 1: 契约对齐（SessionState.overflowMessages / TaskSummary / CleanupReport）

**Files:**
- Modify: `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/api/SessionState.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskSummary.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/CleanupReport.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/memory/api/SessionStateJsonTest.java`

**Interfaces:**
- Produces:
  - `SessionState.overflowMessages(): List<RecentMessage>`（Lombok getter）
  - `TaskSummary { taskId, goal, status, summary, artifactRefs, endedAt }`
  - `CleanupReport { removedSessions, removedTasks, removedPartitions, removedEpisodic, removedAudit }`
- Consumes: `TaskStatus`、`MessageRole`、`MemorySchemaVersion`。

- [x] **Step 1: 更新设计稿 §6.2**

In `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`，把 §6.2 的 `SessionState` 代码块改为：

```text
SessionState {
  schemaVersion: string
  conversationId: string
  rollingSummary: string
  recentMessages: RecentMessage[]
  overflowMessages: RecentMessage[]   // 摘要失败待重试原文，有界，不参与上下文注入
  lastTaskId?: string
  unfinishedTaskId?: string
  taskRefs: TaskRef[]
  activeConstraints: Constraint[]
  summaryUpdatedAt?: timestamp
  updatedAt, expiresAt: timestamp
}
```

并在 §6.2 的「**摘要失败不丢消息。**」条目末尾补一句：

```text
overflow 持久化在 `SessionState.overflowMessages` 中，随会话键一起写入；它只用于重试，不进入上下文装配。
```

- [x] **Step 2: 更新失败测试**

Replace `src/test/java/com/xtfcg/orchestraresearch/memory/api/SessionStateJsonTest.java` with:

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
                .overflowMessages(List.of(
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("待摘要消息").taskId("task-2").at(9L).build()))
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
        assertThat(restored.getOverflowMessages()).hasSize(1);
        assertThat(restored.getOverflowMessages().get(0).getText()).isEqualTo("待摘要消息");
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

- [x] **Step 3: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=SessionStateJsonTest test`

Expected: 编译失败，提示找不到 `getOverflowMessages()` / `overflowMessages(...)`。

- [x] **Step 4: 扩展 SessionState 并新增两个 DTO**

In `src/main/java/com/xtfcg/orchestraresearch/memory/api/SessionState.java`，在 `recentMessages` 字段之后加：

```java
    @Builder.Default
    private List<RecentMessage> overflowMessages = new ArrayList<>();
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskSummary.java`:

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
public class TaskSummary {

    private String taskId;
    private String goal;
    private TaskStatus status;
    private String summary;
    @Builder.Default
    private List<String> artifactRefs = new ArrayList<>();
    private long endedAt;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/CleanupReport.java`:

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
public class CleanupReport {

    private int removedSessions;
    private int removedTasks;
    private int removedPartitions;
    private int removedEpisodic;
    private int removedAudit;
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=SessionStateJsonTest test`

Expected: PASS。

- [x] **Step 6: 提交**

```bash
git add docs/superpowers/specs/2026-10-18-memory-architecture-design.md src/main/java/com/xtfcg/orchestraresearch/memory/api/SessionState.java src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskSummary.java src/main/java/com/xtfcg/orchestraresearch/memory/api/CleanupReport.java src/test/java/com/xtfcg/orchestraresearch/memory/api/SessionStateJsonTest.java
git commit -m "refactor(memory): add short-term session overflow contract"
```

---

## Task 2: 配置绑定与 session 配置项

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/config/SessionMemoryProperties.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`
- Modify: `src/main/resources/application.yaml`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/config/SessionMemoryPropertiesTest.java`

**Interfaces:**
- Produces: `SessionMemoryProperties` getters：`windowSize=20`、`ttlHours=168`、`maxTaskRefs=10`、`summaryMaxChars=2000`、`overflowMax=40`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/config/SessionMemoryPropertiesTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class SessionMemoryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(SessionMemoryProperties.class);
            assertThat(props.getWindowSize()).isEqualTo(20);
            assertThat(props.getTtlHours()).isEqualTo(168);
            assertThat(props.getMaxTaskRefs()).isEqualTo(10);
            assertThat(props.getSummaryMaxChars()).isEqualTo(2000);
            assertThat(props.getOverflowMax()).isEqualTo(40);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.session.window-size=8",
                        "xtfcg.ai.memory.session.ttl-hours=24",
                        "xtfcg.ai.memory.session.overflow-max=5")
                .run(context -> {
                    var props = context.getBean(SessionMemoryProperties.class);
                    assertThat(props.getWindowSize()).isEqualTo(8);
                    assertThat(props.getTtlHours()).isEqualTo(24);
                    assertThat(props.getOverflowMax()).isEqualTo(5);
                });
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=SessionMemoryPropertiesTest test`

Expected: 编译失败，提示缺少 `SessionMemoryProperties`。

- [x] **Step 3: 写配置类并注册 Bean**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/config/SessionMemoryProperties.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

@Data
public class SessionMemoryProperties {

    private int windowSize = 20;
    private int ttlHours = 168;
    private int maxTaskRefs = 10;
    private int summaryMaxChars = 2000;
    private int overflowMax = 40;
}
```

Replace `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java` with:

```java
package com.xtfcg.orchestraresearch.memory.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MemoryConfig {

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.working")
    public WorkingMemoryProperties workingMemoryProperties() {
        return new WorkingMemoryProperties();
    }

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.session")
    public SessionMemoryProperties sessionMemoryProperties() {
        return new SessionMemoryProperties();
    }
}
```

- [x] **Step 4: 加 yaml 配置**

In `src/main/resources/application.yaml`，在 `xtfcg.ai.memory.working` 块之后、`long-term:` 之前插入：

```yaml
      session:
        window-size: 20           # 原文窗口条数（用户/助手各算一条，约 10 轮）
        ttl-hours: 168            # 会话状态滑动 TTL（7 天）
        max-task-refs: 10         # 会话内任务引用上限
        summary-max-chars: 2000   # 会话滚动摘要上限
        overflow-max: 40          # 摘要失败暂存待重试原文上限
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=SessionMemoryPropertiesTest test`

Expected: PASS（2 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/config/SessionMemoryProperties.java src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java src/main/resources/application.yaml src/test/java/com/xtfcg/orchestraresearch/memory/config/SessionMemoryPropertiesTest.java
git commit -m "feat(memory): add session memory config"
```

---

## Task 3: Redis 会话状态存储（含清理）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/SessionStateStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/SessionStateStoreTest.java`

**Interfaces:**
- Produces:
  - `SessionStateStore.find(String conversationId): Optional<SessionState>`
  - `SessionStateStore.save(SessionState state): void`
  - `SessionStateStore.delete(String conversationId): void`
  - `SessionStateStore.cleanup(): int`
- Consumes: `SessionMemoryProperties`、`SessionState`、`MemorySchemaVersion`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/storage/SessionStateStoreTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionStateStoreTest {

    private static final String CONV = "conv-1";
    private static final String KEY = "MEM:SESSION:" + CONV;

    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private SessionStateStore store;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);

        var props = new SessionMemoryProperties();
        props.setTtlHours(168);
        store = new SessionStateStore(redis, props);
    }

    private static SessionState state() {
        return SessionState.builder()
                .conversationId(CONV)
                .rollingSummary("旧摘要")
                .updatedAt(1L)
                .expiresAt(System.currentTimeMillis() + 60_000)
                .build();
    }

    @Test
    void saveUsesSessionKeyAndSlidingTtl() {
        store.save(state());

        var captor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq(KEY), captor.capture(), eq(Duration.ofHours(168)));
        assertThat(captor.getValue()).startsWith("{").contains("conv-1").contains("旧摘要");
    }

    @Test
    void findParsesJsonAndRejectsBadData() {
        when(valueOps.get(KEY)).thenReturn(JSONUtil.toJsonStr(state()));
        assertThat(store.find(CONV)).isPresent();

        when(valueOps.get("MEM:SESSION:bad-json")).thenReturn("{not-json");
        assertThat(store.find("bad-json")).isEmpty();

        var incompatible = SessionState.builder()
                .conversationId("bad-schema").schemaVersion("999").build();
        when(valueOps.get("MEM:SESSION:bad-schema")).thenReturn(JSONUtil.toJsonStr(incompatible));
        assertThat(store.find("bad-schema")).isEmpty();

        var mismatched = SessionState.builder().conversationId("other").build();
        when(valueOps.get("MEM:SESSION:mismatch")).thenReturn(JSONUtil.toJsonStr(mismatched));
        assertThat(store.find("mismatch")).isEmpty();

        var expired = SessionState.builder().conversationId("expired")
                .expiresAt(System.currentTimeMillis() - 1).build();
        when(valueOps.get("MEM:SESSION:expired")).thenReturn(JSONUtil.toJsonStr(expired));
        assertThat(store.find("expired")).isEmpty();
    }

    @Test
    void deleteRemovesSessionKey() {
        store.delete(CONV);

        verify(redis).delete(KEY);
    }

    @Test
    void cleanupRemovesExpiredMalformedAndIncompatibleEntries() {
        var valid = state();
        var expired = SessionState.builder().conversationId("expired")
                .expiresAt(System.currentTimeMillis() - 1).build();
        var incompatible = SessionState.builder()
                .conversationId("bad-schema").schemaVersion("999").build();
        when(redis.keys("MEM:SESSION:*")).thenReturn(Set.of(
                "MEM:SESSION:conv-1", "MEM:SESSION:expired", "MEM:SESSION:bad-json",
                "MEM:SESSION:bad-schema"));
        when(valueOps.get("MEM:SESSION:conv-1")).thenReturn(JSONUtil.toJsonStr(valid));
        when(valueOps.get("MEM:SESSION:expired")).thenReturn(JSONUtil.toJsonStr(expired));
        when(valueOps.get("MEM:SESSION:bad-json")).thenReturn("{not-json");
        when(valueOps.get("MEM:SESSION:bad-schema")).thenReturn(JSONUtil.toJsonStr(incompatible));

        assertThat(store.cleanup()).isEqualTo(3);

        verify(redis, never()).delete("MEM:SESSION:conv-1");
        verify(redis).delete("MEM:SESSION:expired");
        verify(redis).delete("MEM:SESSION:bad-json");
        verify(redis).delete("MEM:SESSION:bad-schema");
    }

    @Test
    void redisFailureDegradesSilently() {
        doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));
        when(redis.keys(anyString())).thenThrow(new RuntimeException("redis down"));
        doThrow(new RuntimeException("redis down")).when(redis).delete(anyString());

        store.save(state());
        assertThat(store.find(CONV)).isEmpty();
        assertThat(store.cleanup()).isZero();
        store.delete(CONV);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=SessionStateStoreTest test`

Expected: 编译失败，提示缺少 `SessionStateStore`。

- [x] **Step 3: 写 SessionStateStore**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/storage/SessionStateStore.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * 会话状态存储：单键 JSON + 滑动 TTL；Redis 故障只降级。
 */
@Slf4j
@Component
public class SessionStateStore {

    static final String KEY_PREFIX = "MEM:SESSION:";

    private final StringRedisTemplate redis;
    private final SessionMemoryProperties props;

    public SessionStateStore(StringRedisTemplate redis, SessionMemoryProperties props) {
        this.redis = redis;
        this.props = props;
    }

    public Optional<SessionState> find(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return Optional.empty();
        }
        try {
            var state = parse(redis.opsForValue().get(key(conversationId)));
            if (state == null
                    || !MemorySchemaVersion.CURRENT.equals(state.getSchemaVersion())
                    || !conversationId.equals(state.getConversationId())
                    || isExpired(state)) {
                return Optional.empty();
            }
            return Optional.of(state);
        } catch (Exception e) {
            log.warn("会话状态读取失败（降级为空）: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public void save(SessionState state) {
        if (state == null || StrUtil.isBlank(state.getConversationId())) {
            return;
        }
        try {
            redis.opsForValue().set(key(state.getConversationId()),
                    JSONUtil.toJsonStr(state), ttl());
        } catch (Exception e) {
            log.warn("会话状态保存失败（不影响任务）: {}", e.getMessage());
        }
    }

    public void delete(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return;
        }
        try {
            redis.delete(key(conversationId));
        } catch (Exception e) {
            log.warn("会话状态删除失败: {}", e.getMessage());
        }
    }

    /**
     * 清理过期/损坏/版本不兼容的会话键。
     *
     * @return 删除的键数量；Redis 故障时返回已删除数量并告警
     */
    public int cleanup() {
        var removed = 0;
        try {
            var keys = redis.keys(KEY_PREFIX + "*");
            if (keys == null || keys.isEmpty()) {
                return 0;
            }
            for (String key : keys) {
                var raw = redis.opsForValue().get(key);
                if (raw == null) {
                    continue;
                }
                var state = parse(raw);
                if (state == null
                        || !MemorySchemaVersion.CURRENT.equals(state.getSchemaVersion())
                        || !key.equals(KEY_PREFIX + state.getConversationId())
                        || isExpired(state)) {
                    redis.delete(key);
                    removed++;
                }
            }
        } catch (Exception e) {
            log.warn("会话状态清理失败（下轮再试）: {}", e.getMessage());
        }
        return removed;
    }

    private static boolean isExpired(SessionState state) {
        return state.getExpiresAt() > 0 && state.getExpiresAt() <= System.currentTimeMillis();
    }

    private String key(String conversationId) {
        return KEY_PREFIX + conversationId;
    }

    private Duration ttl() {
        return Duration.ofHours(Math.max(1, props.getTtlHours()));
    }

    private static SessionState parse(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, SessionState.class);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=SessionStateStoreTest test`

Expected: PASS（5 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/storage/SessionStateStore.java src/test/java/com/xtfcg/orchestraresearch/memory/storage/SessionStateStoreTest.java
git commit -m "feat(memory): add Redis session state store"
```

---

## Task 4: 原文窗口归约器

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionWindowReducer.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionWindowReducerTest.java`

**Interfaces:**
- Produces: `SessionWindowReducer.reduce(List<RecentMessage> current, List<RecentMessage> incoming, int windowSize): WindowResult`；`WindowResult.recentMessages()` / `evictedMessages()`。
- Consumes: `SessionState.RecentMessage`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionWindowReducerTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.api.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SessionWindowReducerTest {

    private static SessionState.RecentMessage msg(String text) {
        return SessionState.RecentMessage.builder()
                .role(MessageRole.USER).text(text).at(1L).build();
    }

    @Test
    void keepsAllWhenUnderWindow() {
        var result = SessionWindowReducer.reduce(List.of(msg("a")), List.of(msg("b")), 20);

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
        assertThat(result.evictedMessages()).isEmpty();
    }

    @Test
    void evictsOldestInOrderWhenOverWindow() {
        var result = SessionWindowReducer.reduce(
                List.of(msg("a"), msg("b")), List.of(msg("c"), msg("d")), 2);

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("c", "d");
        assertThat(result.evictedMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
    }

    @Test
    void skipsNullAndBlankMessages() {
        var result = SessionWindowReducer.reduce(null,
                Arrays.asList(null, msg(" "), msg("有效")), 20);

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("有效");
    }

    @Test
    void windowSizeIsAtLeastOne() {
        var result = SessionWindowReducer.reduce(
                List.of(msg("a"), msg("b")), List.of(msg("c")), 0);

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("c");
        assertThat(result.evictedMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=SessionWindowReducerTest test`

Expected: 编译失败，提示缺少 `SessionWindowReducer`。

- [x] **Step 3: 写窗口归约器**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionWindowReducer.java`:

```java
package com.xtfcg.orchestraresearch.memory.shortterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.SessionState;

import java.util.ArrayList;
import java.util.List;

/**
 * 原文窗口归约：只决定保留哪些消息、淘汰哪些消息，不做摘要。
 */
public final class SessionWindowReducer {

    private SessionWindowReducer() {
    }

    public static WindowResult reduce(List<SessionState.RecentMessage> current,
                                      List<SessionState.RecentMessage> incoming,
                                      int windowSize) {
        var all = new ArrayList<SessionState.RecentMessage>();
        addValid(all, current);
        addValid(all, incoming);

        var size = Math.max(1, windowSize);
        if (all.size() <= size) {
            return new WindowResult(all, List.of());
        }
        var cut = all.size() - size;
        return new WindowResult(new ArrayList<>(all.subList(cut, all.size())),
                new ArrayList<>(all.subList(0, cut)));
    }

    private static void addValid(List<SessionState.RecentMessage> target,
                                 List<SessionState.RecentMessage> source) {
        if (source == null) {
            return;
        }
        for (var message : source) {
            if (message != null && StrUtil.isNotBlank(message.getText())) {
                target.add(message);
            }
        }
    }

    public record WindowResult(List<SessionState.RecentMessage> recentMessages,
                               List<SessionState.RecentMessage> evictedMessages) {
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=SessionWindowReducerTest test`

Expected: PASS（4 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionWindowReducer.java src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionWindowReducerTest.java
git commit -m "feat(memory): add session window reducer"
```

---

## Task 5: 滚动摘要合并与 overflow 重试

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionSummaryConsolidator.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionSummaryConsolidatorTest.java`

**Interfaces:**
- Produces: `SessionSummaryConsolidator.consolidate(String rollingSummary, List<RecentMessage> overflowMessages, List<RecentMessage> evictedMessages): Result`；`Result.rollingSummary()` / `overflowMessages()` / `summaryChanged()`。
- Consumes: `MemorySummarizer.summarize(List<Message>)`、`SessionMemoryProperties`、`SessionState.RecentMessage`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionSummaryConsolidatorTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.api.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SessionSummaryConsolidatorTest {

    private MemorySummarizer summarizer;
    private SessionMemoryProperties props;
    private SessionSummaryConsolidator consolidator;

    @BeforeEach
    void setUp() {
        summarizer = mock(MemorySummarizer.class);
        props = new SessionMemoryProperties();
        consolidator = new SessionSummaryConsolidator(summarizer, props);
    }

    private static SessionState.RecentMessage msg(MessageRole role, String text) {
        return SessionState.RecentMessage.builder().role(role).text(text).at(1L).build();
    }

    @Test
    void successfulMergeClearsOverflowAndIncludesExistingSummary() {
        when(summarizer.summarize(anyList())).thenReturn("新摘要");

        var result = consolidator.consolidate("旧摘要",
                List.of(msg(MessageRole.USER, "旧问题")),
                List.of(msg(MessageRole.ASSISTANT, "新结果")));

        assertThat(result.rollingSummary()).isEqualTo("新摘要");
        assertThat(result.overflowMessages()).isEmpty();
        assertThat(result.summaryChanged()).isTrue();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(summarizer).summarize(captor.capture());
        var input = captor.getValue();
        assertThat(input.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(input.get(0).getText()).contains("旧摘要");
        assertThat(input.get(1)).isInstanceOf(UserMessage.class);
        assertThat(input.get(2)).isInstanceOf(AssistantMessage.class);
    }

    @Test
    void failedMergeKeepsAllPendingMessages() {
        when(summarizer.summarize(anyList())).thenReturn(null);

        var result = consolidator.consolidate("旧摘要", List.of(),
                List.of(msg(MessageRole.USER, "a"), msg(MessageRole.ASSISTANT, "b")));

        assertThat(result.rollingSummary()).isEqualTo("旧摘要");
        assertThat(result.overflowMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
        assertThat(result.summaryChanged()).isFalse();
    }

    @Test
    void retrySucceedsAfterEarlierFailure() {
        when(summarizer.summarize(anyList())).thenReturn(null);
        var failed = consolidator.consolidate("",
                List.of(), List.of(msg(MessageRole.USER, "a")));

        when(summarizer.summarize(anyList())).thenReturn("重试摘要");
        var retried = consolidator.consolidate(failed.rollingSummary(),
                failed.overflowMessages(), List.of(msg(MessageRole.ASSISTANT, "b")));

        assertThat(retried.rollingSummary()).isEqualTo("重试摘要");
        assertThat(retried.overflowMessages()).isEmpty();
    }

    @Test
    void overflowOverCapConvertsOldestToExcerptWithoutLlm() {
        props.setOverflowMax(2);
        when(summarizer.summarize(anyList())).thenReturn(null);

        var result = consolidator.consolidate("",
                List.of(msg(MessageRole.USER, "m1")),
                List.of(msg(MessageRole.USER, "m2"), msg(MessageRole.ASSISTANT, "m3")));

        assertThat(result.rollingSummary()).contains("[未摘要原文] 用户: m1");
        assertThat(result.overflowMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("m2", "m3");
        assertThat(result.summaryChanged()).isTrue();
    }

    @Test
    void oversizedSummaryIsShrunkWhenNothingPending() {
        props.setSummaryMaxChars(10);
        when(summarizer.summarize(anyList())).thenReturn("短摘要");

        var result = consolidator.consolidate("这是一段超过上限的会话摘要", List.of(), List.of());

        assertThat(result.rollingSummary()).isEqualTo("短摘要");
        assertThat(result.summaryChanged()).isTrue();
    }

    @Test
    void oversizedSummaryIsKeptWhenShrinkFails() {
        props.setSummaryMaxChars(10);
        when(summarizer.summarize(anyList())).thenReturn(null);

        var result = consolidator.consolidate("这是一段超过上限的会话摘要", List.of(), List.of());

        assertThat(result.rollingSummary()).isEqualTo("这是一段超过上限的会话摘要");
        assertThat(result.summaryChanged()).isFalse();
    }

    @Test
    void withinLimitAndNoPendingDoesNotCallSummarizer() {
        var result = consolidator.consolidate("短摘要", List.of(), List.of());

        assertThat(result.rollingSummary()).isEqualTo("短摘要");
        assertThat(result.summaryChanged()).isFalse();
        verifyNoInteractions(summarizer);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=SessionSummaryConsolidatorTest test`

Expected: 编译失败，提示缺少 `SessionSummaryConsolidator`。

- [x] **Step 3: 写摘要合并器**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionSummaryConsolidator.java`:

```java
package com.xtfcg.orchestraresearch.memory.shortterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.api.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 窗口淘汰消息的摘要合并：摘要失败保留在 overflow，不丢消息。
 */
@Slf4j
@Component
public class SessionSummaryConsolidator {

    static final String MERGE_INSTRUCTION =
            "请把「原有摘要」与「新增对话」合并为一份新的摘要，保持时间顺序，冗余内容合并。";
    static final String SHRINK_INSTRUCTION = "请压缩以下会话摘要，保留关键结论与用户偏好。";

    private final MemorySummarizer summarizer;
    private final SessionMemoryProperties props;

    public SessionSummaryConsolidator(MemorySummarizer summarizer, SessionMemoryProperties props) {
        this.summarizer = summarizer;
        this.props = props;
    }

    public Result consolidate(String rollingSummary,
                              List<SessionState.RecentMessage> overflowMessages,
                              List<SessionState.RecentMessage> evictedMessages) {
        var summary = StrUtil.nullToEmpty(rollingSummary);
        var pending = new ArrayList<SessionState.RecentMessage>();
        addAll(pending, overflowMessages);
        addAll(pending, evictedMessages);

        var changed = false;
        if (!pending.isEmpty()) {
            var merged = summarize(summary, pending);
            if (StrUtil.isNotBlank(merged)) {
                summary = merged;
                pending.clear();
                changed = true;
            }
        }
        // 合并失败时 pending 非空：本轮不再尝试压缩摘要，避免连续两次失败调用
        if (pending.isEmpty() && summary.length() > Math.max(1, props.getSummaryMaxChars())) {
            var shrunk = shrink(summary);
            if (shrunk != null && shrunk.length() < summary.length()) {
                summary = shrunk;
                changed = true;
            }
        }
        // 摘要失败且 overflow 超限：最早的消息转固定格式摘录，不静默丢内容
        var overflowMax = Math.max(1, props.getOverflowMax());
        if (pending.size() > overflowMax) {
            var excess = pending.size() - overflowMax;
            var excerpt = new StringBuilder();
            for (int i = 0; i < excess; i++) {
                appendExcerpt(excerpt, pending.get(i));
            }
            summary = summary.isBlank() ? excerpt.toString() : summary + "\n" + excerpt;
            pending = new ArrayList<>(pending.subList(excess, pending.size()));
            changed = true;
            log.warn("会话摘要失败且 overflow 超限，{} 条原文已转为摘录", excess);
        }
        return new Result(summary, pending, changed);
    }

    private String summarize(String existingSummary, List<SessionState.RecentMessage> pending) {
        var input = new ArrayList<Message>();
        if (StrUtil.isNotBlank(existingSummary)) {
            input.add(new SystemMessage(MERGE_INSTRUCTION + "\n原有摘要：\n" + existingSummary));
        }
        for (var message : pending) {
            input.add(toMessage(message));
        }
        return summarizer.summarize(input);
    }

    private String shrink(String summary) {
        var shrunk = summarizer.summarize(List.of(
                new SystemMessage(SHRINK_INSTRUCTION + "\n" + summary)));
        if (StrUtil.isBlank(shrunk)) {
            log.warn("会话摘要超限且重新摘要失败，保留原摘要");
            return null;
        }
        return shrunk;
    }

    private static Message toMessage(SessionState.RecentMessage message) {
        var text = StrUtil.nullToEmpty(message.getText());
        return message.getRole() == MessageRole.ASSISTANT
                ? new AssistantMessage(text)
                : new UserMessage(text);
    }

    private static void appendExcerpt(StringBuilder sb, SessionState.RecentMessage message) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append("[未摘要原文] ")
                .append(message.getRole() == MessageRole.ASSISTANT ? "助手: " : "用户: ")
                .append(StrUtil.nullToEmpty(message.getText()));
    }

    private static void addAll(List<SessionState.RecentMessage> target,
                               List<SessionState.RecentMessage> source) {
        if (source == null) {
            return;
        }
        for (var message : source) {
            if (message != null && StrUtil.isNotBlank(message.getText())) {
                target.add(message);
            }
        }
    }

    public record Result(String rollingSummary,
                         List<SessionState.RecentMessage> overflowMessages,
                         boolean summaryChanged) {
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=SessionSummaryConsolidatorTest test`

Expected: PASS（7 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionSummaryConsolidator.java src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionSummaryConsolidatorTest.java
git commit -m "feat(memory): consolidate session summaries with overflow retry"
```

---

## Task 6: SessionMemoryService 与默认实现

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionMemoryService.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/DefaultSessionMemoryService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/DefaultSessionMemoryServiceTest.java`

**Interfaces:**
- Produces:
  - `SessionMemoryService.load(String conversationId): SessionState`
  - `addTurn(String conversationId, SessionState.RecentMessage... messages): void`
  - `mergeTaskOutcome(String conversationId, TaskSummary summary): SessionState`
  - `clear(String conversationId): void`
  - `cleanup(): CleanupReport`
- Consumes: `SessionStateStore`、`SessionSummaryConsolidator`、`SessionWindowReducer`、`SessionMemoryProperties`、`TaskSummary`、`CleanupReport`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/DefaultSessionMemoryServiceTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.api.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.TaskSummary;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultSessionMemoryServiceTest {

    private SessionStateStore store;
    private MemorySummarizer summarizer;
    private SessionMemoryProperties props;
    private DefaultSessionMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(SessionStateStore.class);
        summarizer = mock(MemorySummarizer.class);
        props = new SessionMemoryProperties();
        service = new DefaultSessionMemoryService(store,
                new SessionSummaryConsolidator(summarizer, props), props);
    }

    private static SessionState.RecentMessage msg(MessageRole role, String text) {
        return SessionState.RecentMessage.builder().role(role).text(text).at(1L).build();
    }

    private static SessionState state(List<SessionState.RecentMessage> recent,
                                      List<SessionState.RecentMessage> overflow,
                                      List<SessionState.TaskRef> refs) {
        return SessionState.builder()
                .conversationId("conv-1")
                .recentMessages(new ArrayList<>(recent))
                .overflowMessages(new ArrayList<>(overflow))
                .taskRefs(new ArrayList<>(refs))
                .updatedAt(1L)
                .expiresAt(System.currentTimeMillis() + 60_000)
                .build();
    }

    @Test
    void loadReturnsEmptyStateWhenMissing() {
        when(store.find("conv-1")).thenReturn(Optional.empty());

        var state = service.load("conv-1");

        assertThat(state.getConversationId()).isEqualTo("conv-1");
        assertThat(state.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(state.getRecentMessages()).isEmpty();
        assertThat(state.getOverflowMessages()).isEmpty();
    }

    @Test
    void addTurnWithinWindowSavesMessagesWithoutSummary() {
        when(store.find("conv-1")).thenReturn(Optional.empty());

        service.addTurn("conv-1", msg(MessageRole.USER, "你好"), msg(MessageRole.ASSISTANT, "收到"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("你好", "收到");
        assertThat(saved.getRollingSummary()).isBlank();
        assertThat(saved.getOverflowMessages()).isEmpty();
        assertThat(saved.getExpiresAt()).isGreaterThan(saved.getUpdatedAt());
        verifyNoInteractions(summarizer);
    }

    @Test
    void addTurnBeyondWindowSummarizesEvictedMessages() {
        props.setWindowSize(2);
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(msg(MessageRole.USER, "a"), msg(MessageRole.ASSISTANT, "b")),
                List.of(), List.of())));
        when(summarizer.summarize(anyList())).thenReturn("滚动摘要");

        service.addTurn("conv-1", msg(MessageRole.USER, "c"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("b", "c");
        assertThat(saved.getRollingSummary()).isEqualTo("滚动摘要");
        assertThat(saved.getOverflowMessages()).isEmpty();
        assertThat(saved.getSummaryUpdatedAt()).isNotNull();
    }

    @Test
    void summaryFailureKeepsEvictedMessagesInOverflow() {
        props.setWindowSize(2);
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(msg(MessageRole.USER, "a"), msg(MessageRole.ASSISTANT, "b")),
                List.of(), List.of())));
        when(summarizer.summarize(anyList())).thenReturn(null);

        service.addTurn("conv-1", msg(MessageRole.USER, "c"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("b", "c");
        assertThat(saved.getOverflowMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a");
        assertThat(saved.getRollingSummary()).isBlank();
    }

    @Test
    void nextTurnRetriesOverflow() {
        props.setWindowSize(2);
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(msg(MessageRole.ASSISTANT, "b"), msg(MessageRole.USER, "c")),
                List.of(msg(MessageRole.USER, "a")), List.of())));
        when(summarizer.summarize(anyList())).thenReturn("重试摘要");

        service.addTurn("conv-1", msg(MessageRole.ASSISTANT, "d"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getOverflowMessages()).isEmpty();
        assertThat(saved.getRollingSummary()).isEqualTo("重试摘要");
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("c", "d");
    }

    @Test
    void mergeTaskOutcomeUpsertsAndCapsRefs() {
        props.setMaxTaskRefs(2);
        var refs = List.of(
                SessionState.TaskRef.builder()
                        .taskId("t1").goal("a").status(TaskStatus.SUCCEEDED).endedAt(1L).build(),
                SessionState.TaskRef.builder()
                        .taskId("t2").goal("b").status(TaskStatus.SUCCEEDED).endedAt(2L).build());
        when(store.find("conv-1")).thenReturn(Optional.of(state(List.of(), List.of(), refs)));

        var updated = service.mergeTaskOutcome("conv-1", TaskSummary.builder()
                .taskId("t3").goal("c").status(TaskStatus.SUCCEEDED).summary("完成")
                .artifactRefs(List.of("artifact://r3")).endedAt(3L)
                .build());

        assertThat(updated.getTaskRefs()).extracting(SessionState.TaskRef::getTaskId)
                .containsExactly("t2", "t3");
        assertThat(updated.getLastTaskId()).isEqualTo("t3");
        assertThat(updated.getUnfinishedTaskId()).isNull();
        verify(store).save(updated);
    }

    @Test
    void mergeTaskOutcomeFailedMarksUnfinished() {
        when(store.find("conv-1")).thenReturn(Optional.of(state(List.of(), List.of(), List.of())));

        var updated = service.mergeTaskOutcome("conv-1", TaskSummary.builder()
                .taskId("t1").goal("a").status(TaskStatus.FAILED).summary("失败").endedAt(1L)
                .build());

        assertThat(updated.getUnfinishedTaskId()).isEqualTo("t1");
        assertThat(updated.getLastTaskId()).isEqualTo("t1");
    }

    @Test
    void mergeTaskOutcomeIsIdempotentForSameTask() {
        var existing = SessionState.TaskRef.builder()
                .taskId("t1").goal("old").status(TaskStatus.RUNNING).endedAt(1L).build();
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(), List.of(), List.of(existing))));

        service.mergeTaskOutcome("conv-1", TaskSummary.builder()
                .taskId("t1").goal("new").status(TaskStatus.SUCCEEDED).summary("done").endedAt(2L)
                .build());

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        assertThat(captor.getValue().getTaskRefs()).hasSize(1);
        assertThat(captor.getValue().getTaskRefs().get(0).getGoal()).isEqualTo("new");
    }

    @Test
    void clearDeletesSession() {
        service.clear("conv-1");

        verify(store).delete("conv-1");
    }

    @Test
    void cleanupReportsRemovedSessions() {
        when(store.cleanup()).thenReturn(3);

        var report = service.cleanup();

        assertThat(report.getRemovedSessions()).isEqualTo(3);
        assertThat(report.getRemovedTasks()).isZero();
        assertThat(report.getRemovedPartitions()).isZero();
        assertThat(report.getRemovedEpisodic()).isZero();
        assertThat(report.getRemovedAudit()).isZero();
    }

    @Test
    void blankConversationIdIsIgnored() {
        service.addTurn(" ", msg(MessageRole.USER, "a"));

        verify(store, never()).save(any());
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultSessionMemoryServiceTest test`

Expected: 编译失败，提示缺少 `SessionMemoryService` / `DefaultSessionMemoryService`。

- [x] **Step 3: 写接口**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionMemoryService.java`:

```java
package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.api.CleanupReport;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskSummary;

public interface SessionMemoryService {

    SessionState load(String conversationId);

    void addTurn(String conversationId, SessionState.RecentMessage... messages);

    SessionState mergeTaskOutcome(String conversationId, TaskSummary summary);

    void clear(String conversationId);

    CleanupReport cleanup();
}
```

- [x] **Step 4: 写默认实现**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/DefaultSessionMemoryService.java`:

```java
package com.xtfcg.orchestraresearch.memory.shortterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.CleanupReport;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.TaskSummary;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 短期记忆编排：窗口淘汰、摘要合并、任务引用与清理；存储故障只降级。
 */
@Slf4j
@Service
public class DefaultSessionMemoryService implements SessionMemoryService {

    private final SessionStateStore store;
    private final SessionSummaryConsolidator consolidator;
    private final SessionMemoryProperties props;

    public DefaultSessionMemoryService(SessionStateStore store,
                                       SessionSummaryConsolidator consolidator,
                                       SessionMemoryProperties props) {
        this.store = store;
        this.consolidator = consolidator;
        this.props = props;
    }

    @Override
    public SessionState load(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return SessionState.builder().conversationId(conversationId).build();
        }
        return store.find(conversationId)
                .orElseGet(() -> SessionState.builder().conversationId(conversationId).build());
    }

    @Override
    public void addTurn(String conversationId, SessionState.RecentMessage... messages) {
        if (StrUtil.isBlank(conversationId) || messages == null || messages.length == 0) {
            return;
        }
        var state = load(conversationId);
        var window = SessionWindowReducer.reduce(state.getRecentMessages(),
                Arrays.asList(messages), props.getWindowSize());
        var consolidated = consolidator.consolidate(state.getRollingSummary(),
                state.getOverflowMessages(), window.evictedMessages());

        var now = System.currentTimeMillis();
        var updated = copyWithSession(state)
                .conversationId(conversationId)
                .recentMessages(window.recentMessages())
                .overflowMessages(consolidated.overflowMessages())
                .rollingSummary(consolidated.rollingSummary())
                .summaryUpdatedAt(consolidated.summaryChanged()
                        ? Long.valueOf(now) : state.getSummaryUpdatedAt())
                .updatedAt(now)
                .expiresAt(expiresAt(now))
                .build();
        store.save(updated);
    }

    @Override
    public SessionState mergeTaskOutcome(String conversationId, TaskSummary summary) {
        if (StrUtil.isBlank(conversationId)
                || summary == null || StrUtil.isBlank(summary.getTaskId())) {
            return load(conversationId);
        }
        var state = load(conversationId);
        var refs = new ArrayList<SessionState.TaskRef>();
        for (var ref : safe(state.getTaskRefs())) {
            if (ref != null && !summary.getTaskId().equals(ref.getTaskId())) {
                refs.add(ref);
            }
        }
        refs.add(SessionState.TaskRef.builder()
                .taskId(summary.getTaskId())
                .goal(summary.getGoal())
                .status(summary.getStatus())
                .summary(summary.getSummary())
                .artifactRefs(new ArrayList<>(safe(summary.getArtifactRefs())))
                .endedAt(summary.getEndedAt())
                .build());
        var maxRefs = Math.max(1, props.getMaxTaskRefs());
        if (refs.size() > maxRefs) {
            refs = new ArrayList<>(refs.subList(refs.size() - maxRefs, refs.size()));
        }

        var status = summary.getStatus() == null ? TaskStatus.RUNNING : summary.getStatus();
        var unfinished = switch (status) {
            case SUCCEEDED -> summary.getTaskId().equals(state.getUnfinishedTaskId())
                    ? null : state.getUnfinishedTaskId();
            case FAILED, CANCELLED -> summary.getTaskId();
            case RUNNING -> state.getUnfinishedTaskId();
        };

        var now = System.currentTimeMillis();
        var updated = copyWithSession(state)
                .conversationId(conversationId)
                .lastTaskId(summary.getTaskId())
                .unfinishedTaskId(unfinished)
                .taskRefs(refs)
                .updatedAt(now)
                .expiresAt(expiresAt(now))
                .build();
        store.save(updated);
        return updated;
    }

    @Override
    public void clear(String conversationId) {
        store.delete(conversationId);
    }

    @Override
    public CleanupReport cleanup() {
        return CleanupReport.builder()
                .removedSessions(store.cleanup())
                .build();
    }

    private long expiresAt(long now) {
        return now + Duration.ofHours(Math.max(1, props.getTtlHours())).toMillis();
    }

    private static SessionState.SessionStateBuilder copyWithSession(SessionState state) {
        return SessionState.builder()
                .schemaVersion(state.getSchemaVersion())
                .conversationId(state.getConversationId())
                .rollingSummary(state.getRollingSummary())
                .recentMessages(new ArrayList<>(safe(state.getRecentMessages())))
                .overflowMessages(new ArrayList<>(safe(state.getOverflowMessages())))
                .lastTaskId(state.getLastTaskId())
                .unfinishedTaskId(state.getUnfinishedTaskId())
                .taskRefs(new ArrayList<>(safe(state.getTaskRefs())))
                .activeConstraints(new ArrayList<>(safe(state.getActiveConstraints())))
                .summaryUpdatedAt(state.getSummaryUpdatedAt())
                .updatedAt(state.getUpdatedAt())
                .expiresAt(state.getExpiresAt());
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
```

> 注意：`now` 是 `long`，必须装箱成 `Long`，否则三元表达式会把未选中的 `state.getSummaryUpdatedAt()` 拆箱，null 时 NPE。

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=DefaultSessionMemoryServiceTest test`

Expected: PASS（11 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/SessionMemoryService.java src/main/java/com/xtfcg/orchestraresearch/memory/shortterm/DefaultSessionMemoryService.java src/test/java/com/xtfcg/orchestraresearch/memory/shortterm/DefaultSessionMemoryServiceTest.java
git commit -m "feat(memory): add session memory service"
```

---

## Final Verification

- [x] `mvn -q -DskipTests compile` → BUILD SUCCESS。
- [x] `mvn -q -Dtest=SessionStateJsonTest,SessionMemoryPropertiesTest,SessionStateStoreTest,SessionWindowReducerTest,SessionSummaryConsolidatorTest,DefaultSessionMemoryServiceTest,MigrationCheckTest test` → 全部 PASS（含 Spring 上下文装配回归）。
- [x] `git status --short` → 只包含本阶段新增/修改文件，无意外改动。
- [x] 检查 `memory.shortterm` 没有被 `agent` 包引用：`grep -r "memory.shortterm" src/main/java/com/xtfcg/orchestraresearch/agent` → 无匹配（本阶段不接线）。
- [x] 检查 `SessionState` 序列化往返包含 `overflowMessages`；`ConsolidatingChatMemory` 与 `RedisChatMemoryRepository` 未被修改（`git diff --name-only` 确认）。
- [x] 检查窗口与摘要并存：`addTurn` 保存后的状态同时可能有非空 `recentMessages` 与 `rollingSummary`，摘要不清空窗口。
- [x] 检查摘要失败路径：`overflowMessages` 非空且消息条数守恒（窗口淘汰数 = 摘要成功吸收数 + overflow 保存数 + 摘录转换数）。
