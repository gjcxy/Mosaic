# 记忆模块 v2 第二阶段（工作记忆）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 实现工作记忆的分区写入、单写者校验、确定性合并、`ResumeView` 派生与实体合并；`TaskSnapshot` 仅作内部缓存，不对外暴露。

**Architecture:** 每个执行单元一个 Redis 分区（`MEM:WORKING:{taskId}:{groupId}`），分区内单写者、`seq` 单调、`writeId` 幂等；读取时把所有分区按 `(round, ordinal, groupId)` 排序后折叠成 `TaskState`。合并是纯函数，不调用 LLM、只依赖分区集合；`ResumeView` 是唯一对外恢复视图，`TaskSnapshot` 只存在于 `memory.working` 内部缓存。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring Data Redis · Lombok · Hutool JSON · JUnit 5 · Mockito · AssertJ

**执行状态：** Stage 2 已完成（2026-10-28），记忆模块 60 个定向测试与 Planner 派发断言测试全部通过；改动留在工作区未提交。

## Global Constraints

- Java 17；Spring Boot 3.5.14；沿用 Stage 1 已提交的 `memory.api` 契约。
- 分区 JSON 用 Hutool `JSONUtil`；时间戳统一 epoch millis。
- 分区键：`MEM:WORKING:{taskId}:{groupId}`；写幂等集合键：`MEM:WORKING:WRITES:{taskId}:{groupId}`（内部实现，不对外承诺）。
- 终态分区 `groupId = "__terminal__"`，`round/ordinal = Integer.MAX_VALUE`。
- 合并必须确定性：同一分区集合乱序输入结果一致；不调用 LLM。
- `TaskSnapshot` 只能出现在 `memory.working` 内部，不得出现在 `WorkingMemoryService` 接口、任何 `memory.api` DTO 或管理 REST。
- 记忆存储故障只降级，不抛出到调用方（契约违规与容量上限除外，需显式 `IllegalStateException`）。
- 只跑受影响的测试，不跑全量 `mvn test`。
- 注释与提交信息从简。

## 本阶段前置契约对齐

Stage 1 的 `TaskState.PlanItem` 缺少 `maxStep` / `groupId`，无法从合并后的计划重建 `ResumeView.SubTaskSnapshot`；本阶段先做一次契约对齐（Task 1）。同时补 `TaskIdentity`，与设计稿 §7.2 的 `start(TaskIdentity, ...)` 对齐。

`cleanup()` 不在本阶段实现：Redis TTL 是第一道防线，全局清理与 `SessionState` 一起在 Stage 3 落地。

## 后续阶段（不在本计划内）

| 阶段 | 交付物 | 依赖 |
|---|---|---|
| 3 | 短期记忆：`SessionState` 存储、20 条原文窗口、滚动摘要并存、overflow 重试 | Stage 1 |
| 4 | 晋升：候选提取、准入规则（含偏好）、六类演示场景 | Stage 1、2、3 |
| 5 | 长期记忆：`memory_record` 单表、`user_preference` 表、冲突裁决、审计、删除 | Stage 1、4 |
| 6 | 上下文装配与 Agent 接线：固定段顺序、偏好固定注入、记忆栅栏 | Stage 2-5 |
| 7 | 调试 REST、演示接口与测试 | Stage 2-6 |

---

## Task 1: 契约对齐（TaskIdentity / PlanItem / MemorySource 排序）

**Files:**
- Modify: `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskIdentity.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskState.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySource.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/memory/api/TaskStateJsonTest.java`

**Interfaces:**
- Produces: `TaskIdentity { conversationId, taskId }`；`TaskState.PlanItem` 新增 `maxStep`、`groupId`；`TaskState.Entity` 新增 `source`；`MemorySource.rank(): int`。
- Consumes: 无。

- [x] **Step 1: 更新设计稿**

In `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`:

- 把 §6.1 的 `PlanItem` 行改为：

```text
PlanItem   { id, agent, description, status, dependsOn[], resultRef, round, ordinal, maxStep, groupId }
```

- 把 §6.1 的 `Entity` 行改为：

```text
Entity     { key, type, name, attributes, evidenceRefs[], confidence, source, firstSeenRound, updatedAt }
```

- 在 §6.1 `TaskState` 代码块前补一行：

```text
TaskIdentity { conversationId, taskId }
```

- 在 §12 配置表的 `working.max-entities` 之后补一行：

```text
| `xtfcg.ai.memory.working.summary-max-chars` | 2000 | 工作记忆合并后的滚动摘要上限 |
```

- [x] **Step 2: 写 TaskIdentity 并改造 TaskState**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskIdentity.java`:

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
public class TaskIdentity {

    private String conversationId;
    private String taskId;
}
```

Modify `TaskState.java`:

- Delete the nested `Identity` class.
- Change the field to `private TaskIdentity identity;`
- Add `maxStep` and `groupId` to nested `PlanItem`:

```java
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
        private int maxStep;
        private String groupId;
    }
```

- Add `source` to nested `Entity` (after `confidence`):

```java
        private MemorySource source;
```

- [x] **Step 3: 给 MemorySource 增加确定性的可信度排序**

Replace `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySource.java` with:

```java
package com.xtfcg.orchestraresearch.memory.api;

public enum MemorySource {

    USER_EXPLICIT(5),
    USER_CONFIRMED(5),
    VERIFIED_TOOL(4),
    REPORT_ARTIFACT(3),
    MODEL_INFERENCE(2),
    CHITCHAT(1),
    LEGACY(1);

    private final int rank;

    MemorySource(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }
}
```

- [x] **Step 4: 更新 Stage 1 的 JSON 测试**

Modify `src/test/java/com/xtfcg/orchestraresearch/memory/api/TaskStateJsonTest.java`:

- Change `.identity(TaskState.Identity.builder()...)` to `.identity(TaskIdentity.builder()...)`.
- Add `.maxStep(4)` and `.groupId("solo#0")` to the `PlanItem` builder.
- Add `.source(MemorySource.VERIFIED_TOOL)` to the `Entity` builder.
- Add assertions:

```java
        assertThat(restored.getPlan().get(0).getMaxStep()).isEqualTo(4);
        assertThat(restored.getPlan().get(0).getGroupId()).isEqualTo("solo#0");
        assertThat(restored.getEntities().get(0).getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=TaskStateJsonTest test`

Expected: PASS。

Run: `mvn -q -DskipTests compile`

Expected: BUILD SUCCESS。

- [x] **Step 6: 提交**

```bash
git add docs/superpowers/specs/2026-10-18-memory-architecture-design.md src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskIdentity.java src/main/java/com/xtfcg/orchestraresearch/memory/api/TaskState.java src/main/java/com/xtfcg/orchestraresearch/memory/api/MemorySource.java src/test/java/com/xtfcg/orchestraresearch/memory/api/TaskStateJsonTest.java
git commit -m "refactor(memory): align working memory contracts for resume view"
```

---

## Task 2: 配置绑定与 groupId 分配

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/config/WorkingMemoryProperties.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`
- Modify: `src/main/resources/application.yaml`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/GroupIdAllocator.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/config/WorkingMemoryPropertiesTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/working/GroupIdAllocatorTest.java`

**Interfaces:**
- Produces: `WorkingMemoryProperties`（getters）；`GroupIdAllocator.root() / serial(int) / parallel(String,int)`，常量 `ROOT="root"`、`TERMINAL="__terminal__"`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/config/WorkingMemoryPropertiesTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemoryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(WorkingMemoryProperties.class);
            assertThat(props.getPartitionTtlHours()).isEqualTo(24);
            assertThat(props.getMaxPartitions()).isEqualTo(50);
            assertThat(props.getMaxToolResults()).isEqualTo(20);
            assertThat(props.getMaxFacts()).isEqualTo(100);
            assertThat(props.getMaxEntities()).isEqualTo(50);
            assertThat(props.getSummaryMaxChars()).isEqualTo(2000);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.working.partition-ttl-hours=48",
                        "xtfcg.ai.memory.working.max-entities=7",
                        "xtfcg.ai.memory.working.summary-max-chars=500")
                .run(context -> {
                    var props = context.getBean(WorkingMemoryProperties.class);
                    assertThat(props.getPartitionTtlHours()).isEqualTo(48);
                    assertThat(props.getMaxEntities()).isEqualTo(7);
                    assertThat(props.getSummaryMaxChars()).isEqualTo(500);
                });
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/working/GroupIdAllocatorTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GroupIdAllocatorTest {

    @Test
    void rootAndSerialIdsAreStable() {
        assertThat(GroupIdAllocator.root()).isEqualTo("root");
        assertThat(GroupIdAllocator.serial(0)).isEqualTo("solo#0");
        assertThat(GroupIdAllocator.serial(7)).isEqualTo("solo#7");
    }

    @Test
    void parallelBatchMembersHaveDistinctIds() {
        var first = GroupIdAllocator.parallel("batch-1", 0);
        var second = GroupIdAllocator.parallel("batch-1", 1);

        assertThat(first).isEqualTo("batch-1#0");
        assertThat(second).isEqualTo("batch-1#1");
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void parallelRejectsBlankBatchIdOrNegativeIndex() {
        assertThatThrownBy(() -> GroupIdAllocator.parallel(" ", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GroupIdAllocator.parallel("batch-1", -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=WorkingMemoryPropertiesTest,GroupIdAllocatorTest test`

Expected: 编译失败，提示缺少 `MemoryConfig` / `WorkingMemoryProperties` / `GroupIdAllocator`。

- [x] **Step 3: 写配置类**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/config/WorkingMemoryProperties.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

@Data
public class WorkingMemoryProperties {

    private int partitionTtlHours = 24;
    private int maxPartitions = 50;
    private int maxToolResults = 20;
    private int maxFacts = 100;
    private int maxEntities = 50;
    private int summaryMaxChars = 2000;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`:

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
}
```

- [x] **Step 4: 加 yaml 配置**

In `src/main/resources/application.yaml`, under `xtfcg.ai.memory` (before `long-term:`), add:

```yaml
      working:
        partition-ttl-hours: 24   # 工作记忆分区 TTL
        max-partitions: 50        # 单任务分区数上限
        max-tool-results: 20      # 单任务工具结果引用上限
        max-facts: 100            # 单任务事实上限
        max-entities: 50          # 单任务实体上限
        summary-max-chars: 2000   # 合并后滚动摘要上限
```

- [x] **Step 5: 写 GroupIdAllocator**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/GroupIdAllocator.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

/**
 * 工作记忆分区 ID 约定：root 一个、串行每节点一个、并行批内每个子任务派生独立 ID。
 */
public final class GroupIdAllocator {

    public static final String ROOT = "root";
    public static final String TERMINAL = "__terminal__";

    private GroupIdAllocator() {
    }

    public static String root() {
        return ROOT;
    }

    public static String serial(int ordinal) {
        return "solo#" + ordinal;
    }

    public static String parallel(String batchId, int subTaskIndex) {
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalArgumentException("batchId is blank");
        }
        if (subTaskIndex < 0) {
            throw new IllegalArgumentException("subTaskIndex < 0");
        }
        return batchId + "#" + subTaskIndex;
    }
}
```

- [x] **Step 6: 运行测试**

Run: `mvn -q -Dtest=WorkingMemoryPropertiesTest,GroupIdAllocatorTest test`

Expected: PASS（5 个测试）。

- [x] **Step 7: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/config src/main/java/com/xtfcg/orchestraresearch/memory/working/GroupIdAllocator.java src/main/resources/application.yaml src/test/java/com/xtfcg/orchestraresearch/memory/config src/test/java/com/xtfcg/orchestraresearch/memory/working
git commit -m "feat(memory): add working memory config and group id allocator"
```

---

## Task 3: Redis 分区存储（单写者 / seq / writeId）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/AppendResult.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/WorkingMemoryPartitionStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/WorkingMemoryPartitionStoreTest.java`

**Interfaces:**
- Produces:
  - `WorkingMemoryPartitionStore.save(GroupPartition): void`
  - `find(String taskId, String groupId): Optional<GroupPartition>`
  - `findAll(String taskId): List<GroupPartition>`
  - `append(PartitionWrite, GroupPartition): AppendResult`
  - `deleteAll(String taskId): void`
  - `count(String taskId): int`
  - `AppendResult { APPLIED, DUPLICATE, STALE, FAILED }`
- Consumes: `WorkingMemoryProperties`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/storage/WorkingMemoryPartitionStoreTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkingMemoryPartitionStoreTest {

    private static final String TASK = "task-1";
    private static final String GROUP = "solo#0";

    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private SetOperations<String, String> setOps;
    private WorkingMemoryPartitionStore store;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        setOps = mock(SetOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForSet()).thenReturn(setOps);

        var props = new WorkingMemoryProperties();
        props.setPartitionTtlHours(24);
        store = new WorkingMemoryPartitionStore(redis, props);
    }

    private static GroupPartition partition(long seq) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId(TASK).groupId(GROUP).build())
                .batchId("batch-1")
                .ordinal(1)
                .writer("researcherAgent")
                .round(2)
                .seq(seq)
                .status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("调研新能源汽车").build())
                .updatedAt(10L)
                .build();
    }

    private static PartitionWrite write(String writeId, long seq) {
        return PartitionWrite.builder()
                .writeId(writeId)
                .taskId(TASK)
                .groupId(GROUP)
                .seq(seq)
                .partial(PartialTaskState.builder().rollingSummary("采集完成").build())
                .observedAt(11L)
                .build();
    }

    @Test
    void saveUsesPartitionKeyAndTtl() {
        store.save(partition(1));

        var jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq("MEM:WORKING:" + TASK + ":" + GROUP), jsonCaptor.capture(),
                eq(Duration.ofHours(24)));
        assertThat(jsonCaptor.getValue()).startsWith("{").contains("调研新能源汽车");
    }

    @Test
    void findParsesJsonAndToleratesGarbage() {
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(1)));
        assertThat(store.find(TASK, GROUP)).isPresent();

        when(valueOps.get("MEM:WORKING:" + TASK + ":bad")).thenReturn("{not-json");
        assertThat(store.find(TASK, "bad")).isEmpty();
    }

    @Test
    void findAllSkipsWriteIdKeysAndBadJson() {
        when(redis.keys("MEM:WORKING:" + TASK + ":*"))
                .thenReturn(Set.of("MEM:WORKING:" + TASK + ":" + GROUP,
                        "MEM:WORKING:WRITES:" + TASK + ":" + GROUP,
                        "MEM:WORKING:" + TASK + ":bad"));
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(1)));
        when(valueOps.get("MEM:WORKING:" + TASK + ":bad")).thenReturn("{not-json");

        var all = store.findAll(TASK);

        assertThat(all).hasSize(1);
        assertThat(all.get(0).getIdentity().getGroupId()).isEqualTo(GROUP);
    }

    @Test
    void appendAppliesNewWrite() {
        when(setOps.add(anyString(), any(String[].class))).thenReturn(1L);
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(1)));

        var result = store.append(write("w-2", 2), partition(2));

        assertThat(result).isEqualTo(AppendResult.APPLIED);
        verify(valueOps).set(eq("MEM:WORKING:" + TASK + ":" + GROUP), anyString(), any(Duration.class));
        verify(redis).expire(eq("MEM:WORKING:WRITES:" + TASK + ":" + GROUP), any(Duration.class));
    }

    @Test
    void appendDuplicateWriteIdIsIgnored() {
        when(setOps.add(anyString(), any(String[].class))).thenReturn(0L);

        var result = store.append(write("w-1", 2), partition(2));

        assertThat(result).isEqualTo(AppendResult.DUPLICATE);
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void appendStaleSeqIsRejectedAndWriteIdReleased() {
        when(setOps.add(anyString(), any(String[].class))).thenReturn(1L);
        when(valueOps.get("MEM:WORKING:" + TASK + ":" + GROUP))
                .thenReturn(JSONUtil.toJsonStr(partition(5)));

        var result = store.append(write("w-5", 5), partition(5));

        assertThat(result).isEqualTo(AppendResult.STALE);
        verify(setOps).remove("MEM:WORKING:WRITES:" + TASK + ":" + GROUP, "w-5");
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void deleteAllRemovesPartitionAndWriteKeys() {
        when(redis.keys("MEM:WORKING:" + TASK + ":*"))
                .thenReturn(Set.of("MEM:WORKING:" + TASK + ":" + GROUP));
        when(redis.keys("MEM:WORKING:WRITES:" + TASK + ":*"))
                .thenReturn(Set.of("MEM:WORKING:WRITES:" + TASK + ":" + GROUP));

        store.deleteAll(TASK);

        verify(redis).delete(Set.of("MEM:WORKING:" + TASK + ":" + GROUP,
                "MEM:WORKING:WRITES:" + TASK + ":" + GROUP));
    }

    @Test
    void redisFailureDegradesSilently() {
        doThrow(new RuntimeException("redis down"))
                .when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(redis.keys(anyString())).thenThrow(new RuntimeException("redis down"));
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));

        store.save(partition(1));
        assertThat(store.find(TASK, GROUP)).isEmpty();
        assertThat(store.findAll(TASK)).isEmpty();
        assertThat(store.append(write("w-1", 2), partition(2))).isEqualTo(AppendResult.FAILED);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=WorkingMemoryPartitionStoreTest test`

Expected: 编译失败，提示缺少 `WorkingMemoryPartitionStore` / `AppendResult`。

- [x] **Step 3: 写 AppendResult**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/storage/AppendResult.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

public enum AppendResult {
    APPLIED, DUPLICATE, STALE, FAILED
}
```

- [x] **Step 4: 写 WorkingMemoryPartitionStore**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/storage/WorkingMemoryPartitionStore.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 工作记忆分区存储：单写者、seq 单调、writeId 幂等；Redis 故障只降级。
 */
@Slf4j
@Component
public class WorkingMemoryPartitionStore {

    static final String KEY_PREFIX = "MEM:WORKING:";
    static final String WRITE_PREFIX = "MEM:WORKING:WRITES:";

    private final StringRedisTemplate redis;
    private final WorkingMemoryProperties props;

    public WorkingMemoryPartitionStore(StringRedisTemplate redis, WorkingMemoryProperties props) {
        this.redis = redis;
        this.props = props;
    }

    public void save(GroupPartition partition) {
        if (partition == null || partition.getIdentity() == null) {
            return;
        }
        var taskId = partition.getIdentity().getTaskId();
        var groupId = partition.getIdentity().getGroupId();
        if (StrUtil.isBlank(taskId) || StrUtil.isBlank(groupId)) {
            return;
        }
        try {
            redis.opsForValue().set(key(taskId, groupId), JSONUtil.toJsonStr(partition), ttl());
        } catch (Exception e) {
            log.warn("工作记忆分区保存失败（不影响任务）: {}", e.getMessage());
        }
    }

    public Optional<GroupPartition> find(String taskId, String groupId) {
        if (StrUtil.isBlank(taskId) || StrUtil.isBlank(groupId)) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(parse(redis.opsForValue().get(key(taskId, groupId))));
        } catch (Exception e) {
            log.warn("工作记忆分区读取失败（降级为空）: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public List<GroupPartition> findAll(String taskId) {
        if (StrUtil.isBlank(taskId)) {
            return List.of();
        }
        try {
            Set<String> keys = redis.keys(KEY_PREFIX + taskId + ":*");
            if (keys == null || keys.isEmpty()) {
                return List.of();
            }
            var result = new ArrayList<GroupPartition>();
            for (String key : keys) {
                if (key.startsWith(WRITE_PREFIX)) {
                    continue;
                }
                var partition = parse(redis.opsForValue().get(key));
                if (partition != null) {
                    result.add(partition);
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("工作记忆分区列表读取失败（降级为空）: {}", e.getMessage());
            return List.of();
        }
    }

    public AppendResult append(PartitionWrite write, GroupPartition partition) {
        if (write == null || partition == null || StrUtil.isBlank(write.getWriteId())
                || StrUtil.isBlank(write.getTaskId()) || StrUtil.isBlank(write.getGroupId())) {
            return AppendResult.FAILED;
        }
        var writeKey = writeKey(write.getTaskId(), write.getGroupId());
        var claimed = false;
        try {
            Long added = redis.opsForSet().add(writeKey, write.getWriteId());
            if (added == null) {
                return AppendResult.FAILED;
            }
            claimed = added == 1L;
            // 读取当前分区放在幂等判定之前：Redis 故障统一降级为 FAILED
            var current = parse(redis.opsForValue().get(key(write.getTaskId(), write.getGroupId())));
            if (!claimed) {
                return AppendResult.DUPLICATE;
            }
            if (current != null && current.getSeq() >= write.getSeq()) {
                redis.opsForSet().remove(writeKey, write.getWriteId());
                claimed = false;
                return AppendResult.STALE;
            }
            redis.opsForValue().set(key(write.getTaskId(), write.getGroupId()),
                    JSONUtil.toJsonStr(partition), ttl());
            try {
                redis.expire(writeKey, ttl());
            } catch (Exception e) {
                log.warn("工作记忆写幂等集合 TTL 设置失败（不影响本次写入）: {}", e.getMessage());
            }
            return AppendResult.APPLIED;
        } catch (Exception e) {
            if (claimed) {
                try {
                    redis.opsForSet().remove(writeKey, write.getWriteId());
                } catch (Exception ignored) {
                    // 移除失败时留着 writeId，最多让本次写入在 TTL 内被当成重复；不抛出
                }
            }
            log.warn("工作记忆分区写入失败（不影响任务）: {}", e.getMessage());
            return AppendResult.FAILED;
        }
    }

    public void deleteAll(String taskId) {
        if (StrUtil.isBlank(taskId)) {
            return;
        }
        try {
            var keys = new java.util.LinkedHashSet<String>();
            var partitionKeys = redis.keys(KEY_PREFIX + taskId + ":*");
            if (partitionKeys != null) {
                keys.addAll(partitionKeys);
            }
            var writeKeys = redis.keys(WRITE_PREFIX + taskId + ":*");
            if (writeKeys != null) {
                keys.addAll(writeKeys);
            }
            if (!keys.isEmpty()) {
                redis.delete(keys);
            }
        } catch (Exception e) {
            log.warn("工作记忆分区清理失败: {}", e.getMessage());
        }
    }

    public int count(String taskId) {
        return findAll(taskId).size();
    }

    private String key(String taskId, String groupId) {
        return KEY_PREFIX + taskId + ":" + groupId;
    }

    private String writeKey(String taskId, String groupId) {
        return WRITE_PREFIX + taskId + ":" + groupId;
    }

    private Duration ttl() {
        return Duration.ofHours(Math.max(1, props.getPartitionTtlHours()));
    }

    private static GroupPartition parse(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, GroupPartition.class);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=WorkingMemoryPartitionStoreTest test`

Expected: PASS（8 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/storage src/test/java/com/xtfcg/orchestraresearch/memory/storage
git commit -m "feat(memory): add Redis working memory partition store"
```

---

## Task 4: 分区内 PartialTaskState 累积

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/PartialTaskStateAccumulator.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/working/PartialTaskStateAccumulatorTest.java`

**Interfaces:**
- Produces: `PartialTaskStateAccumulator.accumulate(PartialTaskState base, PartialTaskState delta, WorkingMemoryProperties props): PartialTaskState`。
- Consumes: `PartialTaskState`、`TaskState` 嵌套类型、`WorkingMemoryProperties`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/working/PartialTaskStateAccumulatorTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PartialTaskStateAccumulatorTest {

    private final WorkingMemoryProperties props = new WorkingMemoryProperties();

    @Test
    void nullBaseReturnsDelta() {
        var delta = PartialTaskState.builder().goal("目标").build();

        var result = PartialTaskStateAccumulator.accumulate(null, delta, props);

        assertThat(result.getGoal()).isEqualTo("目标");
    }

    @Test
    void goalKeepsFirstNonBlank() {
        var base = PartialTaskState.builder().goal("原始目标").build();
        var delta = PartialTaskState.builder().goal("新目标").build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getGoal()).isEqualTo("原始目标");
    }

    @Test
    void listsAccumulateAndDropExactDuplicates() {
        var constraint = TaskState.Constraint.builder().id("c1").text("用中文").build();
        var base = PartialTaskState.builder().constraintsAdd(List.of(constraint)).build();
        var delta = PartialTaskState.builder()
                .constraintsAdd(List.of(constraint))
                .openQuestionsAdd(List.of("补贴是否延续？"))
                .build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getConstraintsAdd()).hasSize(1);
        assertThat(result.getOpenQuestionsAdd()).containsExactly("补贴是否延续？");
    }

    @Test
    void latestRollingSummaryWins() {
        var base = PartialTaskState.builder().rollingSummary("旧摘要").build();
        var delta = PartialTaskState.builder().rollingSummary("新摘要").build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getRollingSummary()).isEqualTo("新摘要");
    }

    @Test
    void toolResultsAreCappedToLastN() {
        props.setMaxToolResults(2);
        var base = PartialTaskState.builder()
                .toolResultsAdd(List.of(
                        TaskState.ToolResultRef.builder().stepId("s1").build(),
                        TaskState.ToolResultRef.builder().stepId("s2").build()))
                .build();
        var delta = PartialTaskState.builder()
                .toolResultsAdd(List.of(TaskState.ToolResultRef.builder().stepId("s3").build()))
                .build();

        var result = PartialTaskStateAccumulator.accumulate(base, delta, props);

        assertThat(result.getToolResultsAdd())
                .extracting(TaskState.ToolResultRef::getStepId)
                .containsExactly("s2", "s3");
    }

    @Test
    void factsAndEntitiesAreCapped() {
        props.setMaxFacts(1);
        props.setMaxEntities(1);
        var base = PartialTaskState.builder()
                .factsAdd(List.of(
                        TaskState.Fact.builder().key("f1").text("a").build(),
                        TaskState.Fact.builder().key("f2").text("b").build()))
                .entitiesUpsert(List.of(
                        TaskState.Entity.builder().key("e1").build(),
                        TaskState.Entity.builder().key("e2").build()))
                .build();

        var result = PartialTaskStateAccumulator.accumulate(base, null, props);

        assertThat(result.getFactsAdd()).extracting(TaskState.Fact::getKey).containsExactly("f2");
        assertThat(result.getEntitiesUpsert()).extracting(TaskState.Entity::getKey).containsExactly("e2");
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=PartialTaskStateAccumulatorTest test`

Expected: 编译失败，提示缺少 `PartialTaskStateAccumulator`。

- [x] **Step 3: 写累积器**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/PartialTaskStateAccumulator.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 同一分区内多次 append 的增量累积：只拼接/去重，不做跨分区裁决。
 */
public final class PartialTaskStateAccumulator {

    private PartialTaskStateAccumulator() {
    }

    public static PartialTaskState accumulate(PartialTaskState base, PartialTaskState delta,
                                              WorkingMemoryProperties props) {
        var left = base == null ? new PartialTaskState() : base;
        if (delta == null) {
            return copy(left, props);
        }
        return PartialTaskState.builder()
                .goal(firstNonBlank(left.getGoal(), delta.getGoal()))
                .constraintsAdd(concatDistinct(left.getConstraintsAdd(), delta.getConstraintsAdd()))
                .constraintsRemove(concatDistinct(left.getConstraintsRemove(), delta.getConstraintsRemove()))
                .planUpsert(concatDistinct(left.getPlanUpsert(), delta.getPlanUpsert()))
                .toolResultsAdd(capLast(concatDistinct(left.getToolResultsAdd(), delta.getToolResultsAdd()),
                        props.getMaxToolResults()))
                .todosUpsert(concatDistinct(left.getTodosUpsert(), delta.getTodosUpsert()))
                .todosRemove(concatDistinct(left.getTodosRemove(), delta.getTodosRemove()))
                .factsAdd(capLast(concatDistinct(left.getFactsAdd(), delta.getFactsAdd()),
                        props.getMaxFacts()))
                .entitiesUpsert(capLast(concatDistinct(left.getEntitiesUpsert(), delta.getEntitiesUpsert()),
                        props.getMaxEntities()))
                .openQuestionsAdd(concatDistinct(left.getOpenQuestionsAdd(), delta.getOpenQuestionsAdd()))
                .resolveQuestions(concatDistinct(left.getResolveQuestions(), delta.getResolveQuestions()))
                .rollingSummary(firstNonBlank(delta.getRollingSummary(), left.getRollingSummary()))
                .build();
    }

    private static PartialTaskState copy(PartialTaskState source, WorkingMemoryProperties props) {
        return PartialTaskState.builder()
                .goal(source.getGoal())
                .constraintsAdd(new ArrayList<>(safe(source.getConstraintsAdd())))
                .constraintsRemove(new ArrayList<>(safe(source.getConstraintsRemove())))
                .planUpsert(new ArrayList<>(safe(source.getPlanUpsert())))
                .toolResultsAdd(capLast(new ArrayList<>(safe(source.getToolResultsAdd())),
                        props.getMaxToolResults()))
                .todosUpsert(new ArrayList<>(safe(source.getTodosUpsert())))
                .todosRemove(new ArrayList<>(safe(source.getTodosRemove())))
                .factsAdd(capLast(new ArrayList<>(safe(source.getFactsAdd())),
                        props.getMaxFacts()))
                .entitiesUpsert(capLast(new ArrayList<>(safe(source.getEntitiesUpsert())),
                        props.getMaxEntities()))
                .openQuestionsAdd(new ArrayList<>(safe(source.getOpenQuestionsAdd())))
                .resolveQuestions(new ArrayList<>(safe(source.getResolveQuestions())))
                .rollingSummary(source.getRollingSummary())
                .build();
    }

    private static <T> List<T> concatDistinct(List<T> left, List<T> right) {
        var set = new LinkedHashSet<T>();
        addAll(set, left);
        addAll(set, right);
        return new ArrayList<>(set);
    }

    private static <T> void addAll(LinkedHashSet<T> set, List<T> values) {
        if (values == null) {
            return;
        }
        for (T value : values) {
            if (value != null) {
                set.add(value);
            }
        }
    }

    private static <T> List<T> capLast(List<T> values, int max) {
        if (max <= 0 || values.size() <= max) {
            return values;
        }
        return new ArrayList<>(values.subList(values.size() - max, values.size()));
    }

    private static String firstNonBlank(String first, String second) {
        return StrUtil.isNotBlank(first) ? first : second;
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=PartialTaskStateAccumulatorTest test`

Expected: PASS（6 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/working/PartialTaskStateAccumulator.java src/test/java/com/xtfcg/orchestraresearch/memory/working/PartialTaskStateAccumulatorTest.java
git commit -m "feat(memory): accumulate partial working memory states"
```

---

## Task 5: 确定性合并 + ResumeView

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMergeResult.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMerger.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/ResumeViewBuilder.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMergerTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/working/ResumeViewBuilderTest.java`

**Interfaces:**
- Produces:
  - `WorkingMemoryMerger(WorkingMemoryProperties)`；`merge(List<GroupPartition>): WorkingMemoryMergeResult`
  - `WorkingMemoryMergeResult { TaskState state, List<OmittedPartition> omittedPartitions, List<String> mergedGroupIds }`
  - `ResumeViewBuilder.build(TaskState): ResumeView`
- Consumes: Stage 1 DTOs、`MemorySource.rank()`、`GroupIdAllocator`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMergerTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemoryMergerTest {

    private final WorkingMemoryProperties props = new WorkingMemoryProperties();
    private final WorkingMemoryMerger merger = new WorkingMemoryMerger(props);

    private static GroupPartition partition(String groupId, int round, int ordinal,
                                            PartialTaskState state) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId(groupId).build())
                .ordinal(ordinal)
                .round(round)
                .writer("agent")
                .seq(1)
                .status(PartitionStatus.RUNNING)
                .state(state)
                .updatedAt(1L + round)
                .build();
    }

    private static GroupPartition terminal(PartitionStatus status) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1")
                        .groupId(GroupIdAllocator.TERMINAL).build())
                .ordinal(Integer.MAX_VALUE)
                .round(Integer.MAX_VALUE)
                .writer("system")
                .seq(1)
                .status(status)
                .state(PartialTaskState.builder().build())
                .updatedAt(100L)
                .build();
    }

    @Test
    void mergeIsOrderIndependent() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("调研新能源汽车").build());
        var child = partition("solo#1", 1, 1,
                PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("用中文").source(MemorySource.USER_EXPLICIT)
                                .observedAt(2L).build()))
                        .rollingSummary("采集完成")
                        .build());

        var forward = merger.merge(List.of(root, child)).getState();
        var reversed = merger.merge(List.of(child, root)).getState();

        assertThat(forward).isEqualTo(reversed);
    }

    @Test
    void goalUsesFirstNonBlankInSortedOrder() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("原始目标").build());
        var child = partition("solo#1", 1, 1,
                PartialTaskState.builder().goal("子任务目标").build());

        var state = merger.merge(List.of(root, child)).getState();

        assertThat(state.getGoal()).isEqualTo("原始目标");
    }

    @Test
    void constraintConflictUsesSourceRank() {
        var low = partition("solo#1", 1, 1,
                PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("英文").source(MemorySource.MODEL_INFERENCE)
                                .observedAt(10L).build()))
                        .build());
        var high = partition("solo#2", 2, 2,
                PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("中文").source(MemorySource.USER_EXPLICIT)
                                .observedAt(1L).build()))
                        .build());

        var state = merger.merge(List.of(low, high)).getState();

        assertThat(state.getConstraints()).extracting(TaskState.Constraint::getText)
                .containsExactly("中文");
    }

    @Test
    void planStatusNeverRegressesAndResultRefTakesLatest() {
        var first = partition("solo#1", 1, 1,
                PartialTaskState.builder().planUpsert(List.of(TaskState.PlanItem.builder()
                        .id("p1").agent("researcherAgent").description("采集")
                        .status(PlanItemStatus.DONE).round(1).ordinal(0)
                        .resultRef("artifact://v1").maxStep(4).groupId("solo#1").build())).build());
        var second = partition("solo#2", 2, 2,
                PartialTaskState.builder().planUpsert(List.of(TaskState.PlanItem.builder()
                        .id("p1").agent("researcherAgent").description("采集")
                        .status(PlanItemStatus.RUNNING).round(1).ordinal(0)
                        .resultRef("artifact://v2").maxStep(5).groupId("solo#2").build())).build());

        var item = merger.merge(List.of(first, second)).getState().getPlan().get(0);

        assertThat(item.getStatus()).isEqualTo(PlanItemStatus.DONE);
        assertThat(item.getResultRef()).isEqualTo("artifact://v2");
        assertThat(item.getMaxStep()).isEqualTo(5);
        assertThat(item.getGroupId()).isEqualTo("solo#1");
    }

    @Test
    void todosApplyTombstones() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().todosUpsert(List.of(
                        TaskState.Todo.builder().id("t1").text("采集").status(TodoStatus.PENDING).build(),
                        TaskState.Todo.builder().id("t2").text("分析").status(TodoStatus.PENDING).build()))
                        .build());
        var child = partition("solo#1", 1, 1,
                PartialTaskState.builder().todosRemove(List.of("t2")).build());

        var state = merger.merge(List.of(root, child)).getState();

        assertThat(state.getTodos()).extracting(TaskState.Todo::getId).containsExactly("t1");
    }

    @Test
    void toolResultsDedupeByStepIdAndCapWithNote() {
        props.setMaxToolResults(2);
        var p1 = partition("solo#1", 1, 1,
                PartialTaskState.builder().toolResultsAdd(List.of(
                        TaskState.ToolResultRef.builder().stepId("s1").summary("a").observedAt(1L).build(),
                        TaskState.ToolResultRef.builder().stepId("s2").summary("b").observedAt(2L).build()))
                        .build());
        var p2 = partition("solo#2", 2, 2,
                PartialTaskState.builder().toolResultsAdd(List.of(
                        TaskState.ToolResultRef.builder().stepId("s2").summary("b2").observedAt(3L).build(),
                        TaskState.ToolResultRef.builder().stepId("s3").summary("c").observedAt(4L).build()))
                        .build());

        var state = merger.merge(List.of(p1, p2)).getState();

        assertThat(state.getToolResults()).extracting(TaskState.ToolResultRef::getStepId)
                .containsExactly("s2", "s3");
        assertThat(state.getRollingSummary()).contains("省略 1 条早期工具结果");
    }

    @Test
    void factsMergeByKeyAndConfidence() {
        var low = partition("solo#1", 1, 1,
                PartialTaskState.builder().factsAdd(List.of(TaskState.Fact.builder()
                        .key("market:size").text("增长 20%").confidence(0.6)
                        .source(MemorySource.VERIFIED_TOOL).observedAt(1L).build())).build());
        var high = partition("solo#2", 2, 2,
                PartialTaskState.builder().factsAdd(List.of(TaskState.Fact.builder()
                        .key("market:size").text("增长 30%").confidence(0.9)
                        .source(MemorySource.VERIFIED_TOOL).observedAt(2L).build())).build());

        var state = merger.merge(List.of(low, high)).getState();

        assertThat(state.getFacts()).extracting(TaskState.Fact::getText)
                .containsExactly("增长 30%");
    }

    @Test
    void entitiesMergeAttributesAndEvidence() {
        var first = partition("solo#1", 1, 1,
                PartialTaskState.builder().entitiesUpsert(List.of(TaskState.Entity.builder()
                        .key("ORG:acme").type(EntityType.ORGANIZATION).name("Acme")
                        .attributes(new java.util.LinkedHashMap<>(java.util.Map.of("ticker", "ACME")))
                        .evidenceRefs(List.of(EvidenceRef.builder().kind(EvidenceKind.REPORT)
                                .ref("r1").observedAt(1L).build()))
                        .confidence(0.8).source(MemorySource.VERIFIED_TOOL)
                        .firstSeenRound(1).updatedAt(1L).build())).build());
        var second = partition("solo#2", 2, 2,
                PartialTaskState.builder().entitiesUpsert(List.of(TaskState.Entity.builder()
                        .key("ORG:acme").type(EntityType.ORGANIZATION).name("Acme Inc")
                        .attributes(new java.util.LinkedHashMap<>(java.util.Map.of(
                                "country", "US", "ticker", "ACME2")))
                        .evidenceRefs(List.of(EvidenceRef.builder().kind(EvidenceKind.TOOL_RESULT)
                                .ref("s1").observedAt(2L).build()))
                        .confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                        .firstSeenRound(2).updatedAt(2L).build())).build());

        var entity = merger.merge(List.of(first, second)).getState().getEntities().get(0);

        assertThat(entity.getAttributes()).containsEntry("country", "US");
        assertThat(entity.getAttributes()).containsEntry("ticker", "ACME2");
        assertThat(entity.getEvidenceRefs()).hasSize(2);
        assertThat(entity.getFirstSeenRound()).isEqualTo(1);
    }

    @Test
    void entitiesAreCappedByConfidence() {
        props.setMaxEntities(1);
        var state = merger.merge(List.of(partition("solo#1", 1, 1,
                PartialTaskState.builder().entitiesUpsert(List.of(
                        TaskState.Entity.builder().key("E1").confidence(0.5).build(),
                        TaskState.Entity.builder().key("E2").confidence(0.9).build())).build())))
                .getState();

        assertThat(state.getEntities()).extracting(TaskState.Entity::getKey).containsExactly("E2");
    }

    @Test
    void openQuestionsUnionAndResolve() {
        var p1 = partition("solo#1", 1, 1,
                PartialTaskState.builder()
                        .openQuestionsAdd(List.of("补贴是否延续？", "出口数据？")).build());
        var p2 = partition("solo#2", 2, 2,
                PartialTaskState.builder()
                        .openQuestionsAdd(List.of("竞争格局？"))
                        .resolveQuestions(List.of("出口数据？")).build());

        var state = merger.merge(List.of(p1, p2)).getState();

        assertThat(state.getOpenQuestions()).containsExactly("补贴是否延续？", "竞争格局？");
    }

    @Test
    void terminalPartitionControlsStatus() {
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("调研").build());

        var succeeded = merger.merge(List.of(root, terminal(PartitionStatus.COMPLETED))).getState();
        var cancelled = merger.merge(List.of(root, terminal(PartitionStatus.CANCELLED))).getState();

        assertThat(succeeded.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(cancelled.getStatus()).isEqualTo(TaskStatus.CANCELLED);
    }

    @Test
    void incompatibleSchemaIsOmitted() {
        var bad = GroupPartition.builder()
                .schemaVersion("999")
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("solo#1").build())
                .ordinal(1).round(1).writer("agent").seq(1)
                .status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("坏数据").build())
                .updatedAt(1L).build();
        var root = partition(GroupIdAllocator.ROOT, 0, 0,
                PartialTaskState.builder().goal("好数据").build());

        var result = merger.merge(List.of(bad, root));

        assertThat(result.getState().getGoal()).isEqualTo("好数据");
        assertThat(result.getOmittedPartitions()).hasSize(1);
        assertThat(result.getOmittedPartitions().get(0).getGroupId()).isEqualTo("solo#1");
    }

    @Test
    void emptyPartitionsReturnsRunningState() {
        var result = merger.merge(List.of());

        assertThat(result.getState().getStatus()).isEqualTo(TaskStatus.RUNNING);
        assertThat(result.getState().getGoal()).isEmpty();
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/working/ResumeViewBuilderTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ResumeViewBuilderTest {

    private static TaskState state(TaskStatus status, TaskState.PlanItem... items) {
        return TaskState.builder()
                .goal("调研新能源汽车")
                .plan(List.of(items))
                .status(status)
                .updatedAt(10L)
                .build();
    }

    private static TaskState.PlanItem item(String id, PlanItemStatus status, int ordinal) {
        return TaskState.PlanItem.builder()
                .id(id).agent("researcherAgent").description("子任务" + id)
                .status(status).resultRef("artifact://" + id)
                .round(1).ordinal(ordinal).maxStep(4).groupId("solo#" + ordinal)
                .build();
    }

    @Test
    void partialPlanReportsExecutedPrefix() {
        var view = ResumeViewBuilder.build(state(TaskStatus.RUNNING,
                item("p1", PlanItemStatus.DONE, 0),
                item("p2", PlanItemStatus.RUNNING, 1),
                item("p3", PlanItemStatus.PENDING, 2)));

        assertThat(view.getTargetTask()).isEqualTo("调研新能源汽车");
        assertThat(view.getSubTaskChain()).hasSize(3);
        assertThat(view.getExecutedIndex()).isEqualTo(1);
        assertThat(view.isFinished()).isFalse();
        assertThat(view.getUpdatedAt()).isEqualTo(10L);
        assertThat(view.getSubTaskChain().get(0).getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(view.getSubTaskChain().get(1).getStatus()).isEqualTo(PartitionStatus.RUNNING);
    }

    @Test
    void allDoneFinishedView() {
        var view = ResumeViewBuilder.build(state(TaskStatus.SUCCEEDED,
                item("p1", PlanItemStatus.DONE, 0),
                item("p2", PlanItemStatus.DONE, 1)));

        assertThat(view.getExecutedIndex()).isEqualTo(2);
        assertThat(view.isFinished()).isTrue();
    }

    @Test
    void failedTaskIsNotFinished() {
        var view = ResumeViewBuilder.build(state(TaskStatus.FAILED,
                item("p1", PlanItemStatus.DONE, 0),
                item("p2", PlanItemStatus.FAILED, 1)));

        assertThat(view.getExecutedIndex()).isEqualTo(2);
        assertThat(view.isFinished()).isFalse();
        assertThat(view.getSubTaskChain().get(1).getStatus()).isEqualTo(PartitionStatus.FAILED);
    }

    @Test
    void emptyPlanProducesEmptyChain() {
        var view = ResumeViewBuilder.build(state(TaskStatus.RUNNING));

        assertThat(view.getSubTaskChain()).isEmpty();
        assertThat(view.getExecutedIndex()).isZero();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=WorkingMemoryMergerTest,ResumeViewBuilderTest test`

Expected: 编译失败，提示缺少 `WorkingMemoryMerger` / `ResumeViewBuilder` / `WorkingMemoryMergeResult`。

- [x] **Step 3: 写 MergeResult**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMergeResult.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.TaskState;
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
public class WorkingMemoryMergeResult {

    private TaskState state;
    @Builder.Default
    private List<OmittedPartition> omittedPartitions = new ArrayList<>();
    @Builder.Default
    private List<String> mergedGroupIds = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OmittedPartition {
        private String groupId;
        private String reason;
    }
}
```

- [x] **Step 4: 写 merger**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMerger.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 分区集合 → TaskState 的确定性合并：只读、不调用 LLM、不依赖到达顺序。
 */
@Component
public class WorkingMemoryMerger {

    private final WorkingMemoryProperties props;

    public WorkingMemoryMerger(WorkingMemoryProperties props) {
        this.props = props;
    }

    public WorkingMemoryMergeResult merge(List<GroupPartition> partitions) {
        var omitted = new ArrayList<WorkingMemoryMergeResult.OmittedPartition>();
        var compatible = new ArrayList<GroupPartition>();
        if (partitions != null) {
            for (var partition : partitions) {
                if (partition == null) {
                    continue;
                }
                if (!MemorySchemaVersion.CURRENT.equals(partition.getSchemaVersion())) {
                    omitted.add(omitted(partition, "incompatible schemaVersion"));
                    continue;
                }
                if (partition.getIdentity() == null
                        || StrUtil.isBlank(partition.getIdentity().getTaskId())
                        || StrUtil.isBlank(partition.getIdentity().getGroupId())) {
                    omitted.add(omitted(partition, "missing identity"));
                    continue;
                }
                compatible.add(partition);
            }
        }
        compatible.sort(partitionComparator());
        if (compatible.isEmpty()) {
            return WorkingMemoryMergeResult.builder()
                    .state(TaskState.builder().goal("").status(TaskStatus.RUNNING).build())
                    .omittedPartitions(omitted)
                    .build();
        }

        var root = compatible.get(0);
        var identity = TaskIdentity.builder()
                .conversationId(root.getIdentity().getConversationId())
                .taskId(root.getIdentity().getTaskId())
                .build();
        var constraints = new LinkedHashMap<String, TaskState.Constraint>();
        var constraintsRemove = new LinkedHashSet<String>();
        var plan = new LinkedHashMap<String, TaskState.PlanItem>();
        var toolResults = new LinkedHashMap<String, TaskState.ToolResultRef>();
        var todos = new LinkedHashMap<String, TaskState.Todo>();
        var todosRemove = new LinkedHashSet<String>();
        var facts = new LinkedHashMap<String, TaskState.Fact>();
        var entities = new LinkedHashMap<String, TaskState.Entity>();
        var openQuestions = new LinkedHashSet<String>();
        var resolveQuestions = new LinkedHashSet<String>();
        var summaries = new ArrayList<String>();
        var status = TaskStatus.RUNNING;
        var maxRound = 0;
        var createdAt = Long.MAX_VALUE;
        var updatedAt = Long.MIN_VALUE;
        var droppedToolResults = 0;
        var droppedFacts = 0;
        var droppedEntities = 0;

        for (var partition : compatible) {
            if (!GroupIdAllocator.TERMINAL.equals(partition.getIdentity().getGroupId())) {
                maxRound = Math.max(maxRound, partition.getRound());
            }
            createdAt = Math.min(createdAt, partition.getUpdatedAt());
            updatedAt = Math.max(updatedAt, partition.getUpdatedAt());
            var delta = partition.getState();
            if (delta == null) {
                continue;
            }
            for (var constraint : safe(delta.getConstraintsAdd())) {
                mergeConstraint(constraints, constraint);
            }
            constraintsRemove.addAll(safe(delta.getConstraintsRemove()));
            for (var item : safe(delta.getPlanUpsert())) {
                mergePlan(plan, item);
            }
            for (var result : safe(delta.getToolResultsAdd())) {
                putToolResult(toolResults, result);
            }
            for (var todo : safe(delta.getTodosUpsert())) {
                mergeTodo(todos, todo);
            }
            todosRemove.addAll(safe(delta.getTodosRemove()));
            for (var fact : safe(delta.getFactsAdd())) {
                mergeFact(facts, fact);
            }
            for (var entity : safe(delta.getEntitiesUpsert())) {
                mergeEntity(entities, entity);
            }
            openQuestions.addAll(safe(delta.getOpenQuestionsAdd()));
            resolveQuestions.addAll(safe(delta.getResolveQuestions()));
            if (StrUtil.isNotBlank(delta.getRollingSummary())) {
                summaries.add(delta.getRollingSummary());
            }
            if (GroupIdAllocator.TERMINAL.equals(partition.getIdentity().getGroupId())) {
                status = toTaskStatus(partition.getStatus());
            }
        }

        constraintsRemove.forEach(constraints::remove);
        todosRemove.forEach(todos::remove);
        openQuestions.removeAll(resolveQuestions);

        var toolList = capToolResults(toolResults.values());
        var factList = capFacts(facts.values());
        var entityList = capEntities(entities.values());
        droppedToolResults = toolList.dropped();
        droppedFacts = factList.dropped();
        droppedEntities = entityList.dropped();

        var state = TaskState.builder()
                .identity(identity)
                .goal(goal(compatible))
                .constraints(new ArrayList<>(constraints.values()))
                .plan(new ArrayList<>(plan.values()))
                .toolResults(toolList.items())
                .todos(new ArrayList<>(todos.values()))
                .facts(factList.items())
                .entities(entityList.items())
                .openQuestions(new ArrayList<>(openQuestions))
                .rollingSummary(buildSummary(summaries, droppedToolResults, droppedFacts,
                        droppedEntities, props.getSummaryMaxChars()))
                .status(status)
                .step(maxRound)
                .createdAt(createdAt == Long.MAX_VALUE ? 0 : createdAt)
                .updatedAt(updatedAt == Long.MIN_VALUE ? 0 : updatedAt)
                .build();

        return WorkingMemoryMergeResult.builder()
                .state(state)
                .omittedPartitions(omitted)
                .mergedGroupIds(compatible.stream()
                        .map(p -> p.getIdentity().getGroupId()).toList())
                .build();
    }

    private static WorkingMemoryMergeResult.OmittedPartition omitted(GroupPartition partition,
                                                                     String reason) {
        var groupId = partition.getIdentity() == null ? "" : partition.getIdentity().getGroupId();
        return WorkingMemoryMergeResult.OmittedPartition.builder()
                .groupId(groupId).reason(reason).build();
    }

    private static Comparator<GroupPartition> partitionComparator() {
        return Comparator
                .comparingInt(GroupPartition::getRound)
                .thenComparingInt(GroupPartition::getOrdinal)
                .thenComparingInt(p -> GroupIdAllocator.ROOT.equals(p.getIdentity().getGroupId()) ? 0 : 1)
                .thenComparing(p -> StrUtil.nullToEmpty(p.getIdentity().getGroupId()));
    }

    private static String goal(List<GroupPartition> partitions) {
        for (var partition : partitions) {
            if (partition.getState() != null && StrUtil.isNotBlank(partition.getState().getGoal())) {
                return partition.getState().getGoal();
            }
        }
        return "";
    }

    private static void mergeConstraint(Map<String, TaskState.Constraint> map,
                                        TaskState.Constraint candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getId())) {
            return;
        }
        var current = map.get(candidate.getId());
        if (current == null || compareConstraint(candidate, current) > 0) {
            map.put(candidate.getId(), candidate);
        }
    }

    private static int compareConstraint(TaskState.Constraint left, TaskState.Constraint right) {
        var bySource = Integer.compare(rank(left.getSource()), rank(right.getSource()));
        if (bySource != 0) {
            return bySource;
        }
        var byEvidence = Integer.compare(size(left.getEvidenceRefs()), size(right.getEvidenceRefs()));
        if (byEvidence != 0) {
            return byEvidence;
        }
        var byTime = Long.compare(left.getObservedAt(), right.getObservedAt());
        if (byTime != 0) {
            return byTime;
        }
        return StrUtil.nullToEmpty(left.getText()).compareTo(StrUtil.nullToEmpty(right.getText()));
    }

    private static void mergePlan(Map<String, TaskState.PlanItem> map, TaskState.PlanItem candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getId())) {
            return;
        }
        var current = map.get(candidate.getId());
        if (current == null) {
            map.put(candidate.getId(), candidate);
            return;
        }
        var status = planRank(candidate.getStatus()) > planRank(current.getStatus())
                ? candidate.getStatus() : current.getStatus();
        var resultRef = StrUtil.isNotBlank(candidate.getResultRef())
                ? candidate.getResultRef() : current.getResultRef();
        var maxStep = Math.max(current.getMaxStep(), candidate.getMaxStep());
        var groupId = StrUtil.isNotBlank(current.getGroupId())
                ? current.getGroupId() : candidate.getGroupId();
        var dependsOn = new LinkedHashSet<>(safe(current.getDependsOn()));
        dependsOn.addAll(safe(candidate.getDependsOn()));
        map.put(candidate.getId(), TaskState.PlanItem.builder()
                .id(current.getId())
                .agent(firstNonBlank(current.getAgent(), candidate.getAgent()))
                .description(firstNonBlank(current.getDescription(), candidate.getDescription()))
                .status(status)
                .dependsOn(new ArrayList<>(dependsOn))
                .resultRef(resultRef)
                .round(current.getRound())
                .ordinal(current.getOrdinal())
                .maxStep(maxStep)
                .groupId(groupId)
                .build());
    }

    private static void putToolResult(Map<String, TaskState.ToolResultRef> map,
                                      TaskState.ToolResultRef candidate) {
        if (candidate == null) {
            return;
        }
        var key = StrUtil.isNotBlank(candidate.getStepId())
                ? candidate.getStepId()
                : StrUtil.nullToEmpty(candidate.getTool()) + "|" + StrUtil.nullToEmpty(candidate.getArtifactRef());
        var current = map.get(key);
        if (current == null || candidate.getObservedAt() >= current.getObservedAt()) {
            map.put(key, candidate);
        }
    }

    private static void mergeTodo(Map<String, TaskState.Todo> map, TaskState.Todo candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getId())) {
            return;
        }
        var current = map.get(candidate.getId());
        if (current == null || todoRank(candidate.getStatus()) > todoRank(current.getStatus())) {
            map.put(candidate.getId(), candidate);
        }
    }

    private static void mergeFact(Map<String, TaskState.Fact> map, TaskState.Fact candidate) {
        if (candidate == null) {
            return;
        }
        var key = StrUtil.isNotBlank(candidate.getKey())
                ? candidate.getKey() : "text:" + StrUtil.nullToEmpty(candidate.getText());
        var current = map.get(key);
        if (current == null || compareFact(candidate, current) > 0) {
            map.put(key, candidate);
        }
    }

    private static int compareFact(TaskState.Fact left, TaskState.Fact right) {
        var bySource = Integer.compare(rank(left.getSource()), rank(right.getSource()));
        if (bySource != 0) {
            return bySource;
        }
        var byConfidence = Double.compare(left.getConfidence(), right.getConfidence());
        if (byConfidence != 0) {
            return byConfidence;
        }
        var byTime = Long.compare(left.getObservedAt(), right.getObservedAt());
        if (byTime != 0) {
            return byTime;
        }
        return StrUtil.nullToEmpty(left.getText()).compareTo(StrUtil.nullToEmpty(right.getText()));
    }

    private static void mergeEntity(Map<String, TaskState.Entity> map, TaskState.Entity candidate) {
        if (candidate == null || StrUtil.isBlank(candidate.getKey())) {
            return;
        }
        var current = map.get(candidate.getKey());
        if (current == null) {
            map.put(candidate.getKey(), candidate);
            return;
        }
        var candidateWins = compareEntity(candidate, current) > 0;
        var winner = candidateWins ? candidate : current;
        var attributes = new LinkedHashMap<>(safeMap(current.getAttributes()));
        for (var entry : safeMap(candidate.getAttributes()).entrySet()) {
            if (!attributes.containsKey(entry.getKey()) || candidateWins) {
                attributes.put(entry.getKey(), entry.getValue());
            }
        }
        var evidence = new LinkedHashSet<>(safe(current.getEvidenceRefs()));
        evidence.addAll(safe(candidate.getEvidenceRefs()));
        map.put(candidate.getKey(), TaskState.Entity.builder()
                .key(current.getKey())
                .type(winner.getType() != null ? winner.getType() : current.getType())
                .name(firstNonBlank(winner.getName(), current.getName()))
                .attributes(attributes)
                .evidenceRefs(new ArrayList<>(evidence))
                .confidence(Math.max(current.getConfidence(), candidate.getConfidence()))
                .source(compareSource(current.getSource(), candidate.getSource()))
                .firstSeenRound(Math.min(current.getFirstSeenRound(), candidate.getFirstSeenRound()))
                .updatedAt(Math.max(current.getUpdatedAt(), candidate.getUpdatedAt()))
                .build());
    }

    private static MemorySource compareSource(MemorySource left, MemorySource right) {
        return rank(right) > rank(left) ? right : left;
    }

    private static int compareEntity(TaskState.Entity left, TaskState.Entity right) {
        var bySource = Integer.compare(rank(left.getSource()), rank(right.getSource()));
        if (bySource != 0) {
            return bySource;
        }
        var byConfidence = Double.compare(left.getConfidence(), right.getConfidence());
        if (byConfidence != 0) {
            return byConfidence;
        }
        var byTime = Long.compare(left.getUpdatedAt(), right.getUpdatedAt());
        if (byTime != 0) {
            return byTime;
        }
        return StrUtil.nullToEmpty(left.getName()).compareTo(StrUtil.nullToEmpty(right.getName()));
    }

    private CapResult<TaskState.ToolResultRef> capToolResults(Collection<TaskState.ToolResultRef> values) {
        var list = new ArrayList<>(values);
        var max = Math.max(1, props.getMaxToolResults());
        var dropped = Math.max(0, list.size() - max);
        if (dropped > 0) {
            list = new ArrayList<>(list.subList(list.size() - max, list.size()));
        }
        return new CapResult<>(list, dropped);
    }

    private CapResult<TaskState.Fact> capFacts(Collection<TaskState.Fact> values) {
        var list = new ArrayList<>(values);
        list.sort(Comparator
                .comparingInt((TaskState.Fact f) -> rank(f.getSource())).reversed()
                .thenComparing(Comparator.comparingDouble(TaskState.Fact::getConfidence).reversed())
                .thenComparing(Comparator.comparingLong(TaskState.Fact::getObservedAt).reversed())
                .thenComparing(f -> StrUtil.nullToEmpty(f.getKey())));
        var max = Math.max(1, props.getMaxFacts());
        var dropped = Math.max(0, list.size() - max);
        if (dropped > 0) {
            list = new ArrayList<>(list.subList(0, max));
        }
        list.sort(Comparator.comparing(f -> StrUtil.nullToEmpty(f.getKey())));
        return new CapResult<>(list, dropped);
    }

    private CapResult<TaskState.Entity> capEntities(Collection<TaskState.Entity> values) {
        var list = new ArrayList<>(values);
        list.sort(Comparator
                .comparingInt((TaskState.Entity e) -> rank(e.getSource())).reversed()
                .thenComparing(Comparator.comparingDouble(TaskState.Entity::getConfidence).reversed())
                .thenComparing(Comparator.comparingInt(
                        (TaskState.Entity e) -> size(e.getEvidenceRefs())).reversed())
                .thenComparing(e -> StrUtil.nullToEmpty(e.getKey())));
        var max = Math.max(1, props.getMaxEntities());
        var dropped = Math.max(0, list.size() - max);
        if (dropped > 0) {
            list = new ArrayList<>(list.subList(0, max));
        }
        list.sort(Comparator.comparing(e -> StrUtil.nullToEmpty(e.getKey())));
        return new CapResult<>(list, dropped);
    }

    private static String buildSummary(List<String> summaries, int droppedToolResults,
                                       int droppedFacts, int droppedEntities, int maxChars) {
        var distinct = new ArrayList<String>();
        for (var summary : summaries) {
            if (StrUtil.isNotBlank(summary) && !distinct.contains(summary)) {
                distinct.add(summary);
            }
        }
        var notes = new ArrayList<String>();
        if (droppedToolResults > 0) {
            notes.add("省略 " + droppedToolResults + " 条早期工具结果");
        }
        if (droppedFacts > 0) {
            notes.add("省略 " + droppedFacts + " 条低置信事实");
        }
        if (droppedEntities > 0) {
            notes.add("省略 " + droppedEntities + " 个低置信实体");
        }
        var kept = new ArrayList<String>();
        var omittedSummaries = 0;
        for (var summary : distinct) {
            var candidate = new ArrayList<>(kept);
            candidate.add(summary);
            candidate.addAll(notes);
            if (String.join("\n", candidate).length() <= maxChars) {
                kept.add(summary);
            } else {
                omittedSummaries++;
            }
        }
        if (omittedSummaries > 0) {
            notes.add("省略 " + omittedSummaries + " 条分区摘要");
        }
        var result = new ArrayList<>(kept);
        result.addAll(notes);
        return String.join("\n", result);
    }

    private static TaskStatus toTaskStatus(PartitionStatus status) {
        if (status == null) {
            return TaskStatus.RUNNING;
        }
        return switch (status) {
            case COMPLETED -> TaskStatus.SUCCEEDED;
            case FAILED -> TaskStatus.FAILED;
            case CANCELLED -> TaskStatus.CANCELLED;
            case RUNNING -> TaskStatus.RUNNING;
        };
    }

    private static int planRank(PlanItemStatus status) {
        if (status == null) {
            return 0;
        }
        return switch (status) {
            case PENDING -> 0;
            case RUNNING -> 1;
            case DONE, FAILED, CANCELLED -> 2;
        };
    }

    private static int todoRank(TodoStatus status) {
        if (status == null) {
            return 0;
        }
        return switch (status) {
            case PENDING -> 0;
            case RUNNING -> 1;
            case DONE, CANCELLED -> 2;
        };
    }

    private static int rank(MemorySource source) {
        return source == null ? 0 : source.rank();
    }

    private static int size(Collection<?> values) {
        return values == null ? 0 : values.size();
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static Map<String, String> safeMap(Map<String, String> values) {
        return values == null ? Map.of() : values;
    }

    private static String firstNonBlank(String first, String second) {
        return StrUtil.isNotBlank(first) ? first : second;
    }

    private record CapResult<T>(List<T> items, int dropped) {
    }
}
```

- [x] **Step 5: 写 ResumeViewBuilder**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/ResumeViewBuilder.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class ResumeViewBuilder {

    private ResumeViewBuilder() {
    }

    public static ResumeView build(TaskState state) {
        var plan = new ArrayList<>(state.getPlan() == null ? List.<TaskState.PlanItem>of() : state.getPlan());
        plan.sort(Comparator
                .comparingInt(TaskState.PlanItem::getRound)
                .thenComparingInt(TaskState.PlanItem::getOrdinal)
                .thenComparing(item -> item.getId() == null ? "" : item.getId()));
        var chain = new ArrayList<ResumeView.SubTaskSnapshot>();
        var executed = 0;
        var stillRunning = true;
        for (var item : plan) {
            var status = toPartitionStatus(item.getStatus());
            chain.add(ResumeView.SubTaskSnapshot.builder()
                    .agent(item.getAgent())
                    .subTask(item.getDescription())
                    .maxStep(item.getMaxStep())
                    .result(item.getResultRef())
                    .groupId(item.getGroupId())
                    .round(item.getRound())
                    .ordinal(item.getOrdinal())
                    .status(status)
                    .build());
            if (stillRunning && status != PartitionStatus.RUNNING) {
                executed++;
            } else {
                stillRunning = false;
            }
        }
        return ResumeView.builder()
                .targetTask(state.getGoal() == null ? "" : state.getGoal())
                .subTaskChain(chain)
                .executedIndex(executed)
                .finished(state.getStatus() == TaskStatus.SUCCEEDED)
                .updatedAt(state.getUpdatedAt())
                .build();
    }

    private static PartitionStatus toPartitionStatus(PlanItemStatus status) {
        if (status == null) {
            return PartitionStatus.RUNNING;
        }
        return switch (status) {
            case PENDING, RUNNING -> PartitionStatus.RUNNING;
            case DONE -> PartitionStatus.COMPLETED;
            case FAILED -> PartitionStatus.FAILED;
            case CANCELLED -> PartitionStatus.CANCELLED;
        };
    }
}
```

- [x] **Step 6: 运行测试**

Run: `mvn -q -Dtest=WorkingMemoryMergerTest,ResumeViewBuilderTest test`

Expected: PASS（17 个测试）。

- [x] **Step 7: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMergeResult.java src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMerger.java src/main/java/com/xtfcg/orchestraresearch/memory/working/ResumeViewBuilder.java src/test/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryMergerTest.java src/test/java/com/xtfcg/orchestraresearch/memory/working/ResumeViewBuilderTest.java
git commit -m "feat(memory): deterministic working memory merge and resume view"
```

---

## Task 6: WorkingMemoryService 与内部 TaskSnapshot 缓存

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/TaskSnapshot.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemorySnapshotCache.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryService.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/working/DefaultWorkingMemoryService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemorySnapshotCacheTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/working/DefaultWorkingMemoryServiceTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryServiceContractTest.java`

**Interfaces:**
- Produces:
  - `WorkingMemoryService.start(TaskIdentity, String groupId, String batchId, int ordinal, int round, String writer, String taskText): GroupPartition`
  - `append(PartitionWrite): void`
  - `load(String taskId, String groupId): Optional<GroupPartition>`
  - `loadAll(String taskId): List<GroupPartition>`
  - `merge(String taskId): TaskState`
  - `finish(TaskIdentity identity, TaskStatus status, TaskOutcome outcome): TaskState`
  - `restore(String taskId): Optional<ResumeView>`
- `TaskSnapshot` and `WorkingMemorySnapshotCache` are package-visible/internal; never appear in the interface.

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemorySnapshotCacheTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.TaskState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemorySnapshotCacheTest {

    @Test
    void putGetAndInvalidate() {
        var cache = new WorkingMemorySnapshotCache();
        var snapshot = TaskSnapshot.builder()
                .taskId("task-1")
                .mergedState(TaskState.builder().build())
                .updatedAt(1L)
                .build();

        cache.put(snapshot);
        assertThat(cache.get("task-1")).contains(snapshot);

        cache.invalidate("task-1");
        assertThat(cache.get("task-1")).isEmpty();
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryServiceContractTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemoryServiceContractTest {

    @Test
    void noPublicMethodExposesTaskSnapshot() {
        for (Method method : WorkingMemoryService.class.getMethods()) {
            assertThat(method.getReturnType()).isNotEqualTo(TaskSnapshot.class);
            assertThat(method.getGenericReturnType().getTypeName()).doesNotContain("TaskSnapshot");
        }
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/working/DefaultWorkingMemoryServiceTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.AppendResult;
import com.xtfcg.orchestraresearch.memory.storage.WorkingMemoryPartitionStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultWorkingMemoryServiceTest {

    private WorkingMemoryPartitionStore store;
    private WorkingMemorySnapshotCache cache;
    private WorkingMemoryProperties props;
    private DefaultWorkingMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(WorkingMemoryPartitionStore.class);
        cache = spy(new WorkingMemorySnapshotCache());
        props = new WorkingMemoryProperties();
        service = new DefaultWorkingMemoryService(store, new WorkingMemoryMerger(props), cache, props);
    }

    private static TaskIdentity identity() {
        return TaskIdentity.builder().conversationId("conv-1").taskId("task-1").build();
    }

    private static GroupPartition partition(String groupId, long seq, String writer,
                                            PartialTaskState state) {
        return GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId(groupId).build())
                .ordinal(0).round(0).writer(writer).seq(seq)
                .status(PartitionStatus.RUNNING).state(state).updatedAt(1L)
                .build();
    }

    @Test
    void startCreatesRootPartition() {
        when(store.find("task-1", GroupIdAllocator.ROOT)).thenReturn(Optional.empty());
        when(store.count("task-1")).thenReturn(0);

        var root = service.start(identity(), GroupIdAllocator.ROOT, null, 0, 0,
                "planner", "调研新能源汽车");

        assertThat(root.getIdentity().getGroupId()).isEqualTo(GroupIdAllocator.ROOT);
        assertThat(root.getState().getGoal()).isEqualTo("调研新能源汽车");
        assertThat(root.getSeq()).isEqualTo(1);
        assertThat(root.getStatus()).isEqualTo(PartitionStatus.RUNNING);
        verify(store).save(root);
    }

    @Test
    void startRejectsDifferentWriterForSameGroup() {
        when(store.find("task-1", "solo#1")).thenReturn(Optional.of(
                partition("solo#1", 1, "agent-a", PartialTaskState.builder().build())));

        assertThatThrownBy(() -> service.start(identity(), "solo#1", null, 1, 1,
                "agent-b", "子任务"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("single-writer");
    }

    @Test
    void startIsIdempotentForSameWriter() {
        var existing = partition("solo#1", 1, "agent-a", PartialTaskState.builder().build());
        when(store.find("task-1", "solo#1")).thenReturn(Optional.of(existing));

        var result = service.start(identity(), "solo#1", null, 1, 1, "agent-a", "子任务");

        assertThat(result).isSameAs(existing);
        verify(store, never()).save(any());
    }

    @Test
    void startEnforcesMaxPartitions() {
        when(store.find("task-1", "solo#9")).thenReturn(Optional.empty());
        props.setMaxPartitions(1);
        when(store.count("task-1")).thenReturn(1);

        assertThatThrownBy(() -> service.start(identity(), "solo#9", null, 9, 1,
                "agent", "子任务"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("max partitions");
    }

    @Test
    void appendAccumulatesPartialAndInvalidatesCache() {
        var existing = partition("solo#1", 1, "agent-a",
                PartialTaskState.builder().goal("子任务").build());
        when(store.find("task-1", "solo#1")).thenReturn(Optional.of(existing));
        when(store.append(any(), any())).thenReturn(AppendResult.APPLIED);

        var write = PartitionWrite.builder()
                .writeId("w-2").taskId("task-1").groupId("solo#1").seq(2)
                .partial(PartialTaskState.builder()
                        .constraintsAdd(List.of(TaskState.Constraint.builder()
                                .id("c1").text("用中文").source(MemorySource.USER_EXPLICIT).build()))
                        .build())
                .observedAt(2L).build();

        service.append(write);

        var captor = ArgumentCaptor.forClass(GroupPartition.class);
        verify(store).append(eq(write), captor.capture());
        assertThat(captor.getValue().getSeq()).isEqualTo(2);
        assertThat(captor.getValue().getState().getConstraintsAdd()).hasSize(1);
        verify(cache, atLeastOnce()).invalidate("task-1");
    }

    @Test
    void appendMissingPartitionIsIgnored() {
        when(store.find("task-1", "solo#1")).thenReturn(Optional.empty());

        service.append(PartitionWrite.builder()
                .writeId("w-1").taskId("task-1").groupId("solo#1").seq(1)
                .partial(PartialTaskState.builder().build()).observedAt(1L).build());

        verify(store, never()).append(any(), any());
    }

    @Test
    void mergeCachesSnapshotAndAppendInvalidates() {
        var root = partition(GroupIdAllocator.ROOT, 1, "planner",
                PartialTaskState.builder().goal("调研").build());
        when(store.findAll("task-1")).thenReturn(List.of(root));

        assertThat(service.merge("task-1").getGoal()).isEqualTo("调研");
        service.merge("task-1");
        verify(store, times(1)).findAll("task-1");

        when(store.find("task-1", "solo#1")).thenReturn(Optional.of(
                partition("solo#1", 1, "agent-a", PartialTaskState.builder().build())));
        when(store.append(any(), any())).thenReturn(AppendResult.APPLIED);
        service.append(PartitionWrite.builder()
                .writeId("w-2").taskId("task-1").groupId("solo#1").seq(2)
                .partial(PartialTaskState.builder().build()).observedAt(2L).build());

        service.merge("task-1");
        verify(store, times(2)).findAll("task-1");
    }

    @Test
    void finishWritesTerminalPartitionAndIsIdempotent() {
        var root = partition(GroupIdAllocator.ROOT, 1, "planner",
                PartialTaskState.builder().goal("调研").build());
        var preTerminal = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1")
                        .groupId(GroupIdAllocator.TERMINAL).build())
                .ordinal(Integer.MAX_VALUE).round(Integer.MAX_VALUE)
                .writer("system").seq(1).status(PartitionStatus.COMPLETED)
                .state(PartialTaskState.builder().build()).updatedAt(2L).build();
        when(store.find("task-1", GroupIdAllocator.TERMINAL)).thenReturn(Optional.empty());
        when(store.findAll("task-1")).thenReturn(List.of(root, preTerminal));

        var first = service.finish(identity(), TaskStatus.SUCCEEDED,
                TaskOutcome.builder().status(TaskStatus.SUCCEEDED).build());

        var captor = ArgumentCaptor.forClass(GroupPartition.class);
        verify(store).save(captor.capture());
        assertThat(captor.getValue().getIdentity().getGroupId()).isEqualTo(GroupIdAllocator.TERMINAL);
        assertThat(captor.getValue().getStatus()).isEqualTo(PartitionStatus.COMPLETED);
        assertThat(first.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);

        when(store.find("task-1", GroupIdAllocator.TERMINAL)).thenReturn(Optional.of(
                captor.getValue()));
        service.finish(identity(), TaskStatus.SUCCEEDED,
                TaskOutcome.builder().status(TaskStatus.SUCCEEDED).build());
        verify(store, times(1)).save(any());
    }

    @Test
    void restoreReturnsEmptyForSucceededAndViewForFailed() {
        var root = partition(GroupIdAllocator.ROOT, 1, "planner",
                PartialTaskState.builder().goal("调研")
                        .planUpsert(List.of(TaskState.PlanItem.builder()
                                .id("p1").agent("researcherAgent").description("采集")
                                .status(PlanItemStatus.FAILED).round(1).ordinal(0).build()))
                        .build());
        var terminal = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1")
                        .groupId(GroupIdAllocator.TERMINAL).build())
                .ordinal(Integer.MAX_VALUE).round(Integer.MAX_VALUE)
                .writer("system").seq(1).status(PartitionStatus.COMPLETED)
                .state(PartialTaskState.builder().build()).updatedAt(2L).build();
        when(store.findAll("task-1")).thenReturn(List.of(root, terminal));

        assertThat(service.restore("task-1")).isEmpty();

        cache.invalidate("task-1");
        var failed = GroupPartition.builder()
                .identity(terminal.getIdentity()).ordinal(Integer.MAX_VALUE).round(Integer.MAX_VALUE)
                .writer("system").seq(1).status(PartitionStatus.FAILED)
                .state(PartialTaskState.builder().build()).updatedAt(3L).build();
        when(store.findAll("task-1")).thenReturn(List.of(root, failed));

        var view = service.restore("task-1");
        assertThat(view).isPresent();
        assertThat(view.get().isFinished()).isFalse();
        assertThat(view.get().getSubTaskChain()).hasSize(1);
    }

    @Test
    void restoreEmptyWhenNoPartitions() {
        when(store.findAll("task-1")).thenReturn(List.of());

        assertThat(service.restore("task-1")).isEmpty();
        assertThat(service.merge("task-1").getStatus()).isEqualTo(TaskStatus.RUNNING);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=WorkingMemorySnapshotCacheTest,WorkingMemoryServiceContractTest,DefaultWorkingMemoryServiceTest test`

Expected: 编译失败，提示缺少 `TaskSnapshot` / `WorkingMemorySnapshotCache` / `WorkingMemoryService` / `DefaultWorkingMemoryService`。

- [x] **Step 3: 写内部 TaskSnapshot 与缓存**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/TaskSnapshot.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.TaskState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 工作记忆内部缓存：不属于对外契约，不得出现在 memory.api / REST / DTO 中。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
class TaskSnapshot {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private String taskId;
    private TaskState mergedState;
    private boolean finished;
    private long updatedAt;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemorySnapshotCache.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
class WorkingMemorySnapshotCache {

    private final ConcurrentHashMap<String, TaskSnapshot> cache = new ConcurrentHashMap<>();

    public Optional<TaskSnapshot> get(String taskId) {
        return taskId == null ? Optional.empty() : Optional.ofNullable(cache.get(taskId));
    }

    public void put(TaskSnapshot snapshot) {
        if (snapshot != null && snapshot.getTaskId() != null) {
            cache.put(snapshot.getTaskId(), snapshot);
        }
    }

    public void invalidate(String taskId) {
        if (taskId != null) {
            cache.remove(taskId);
        }
    }

    public void clear() {
        cache.clear();
    }
}
```

- [x] **Step 4: 写 service 接口与实现**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/WorkingMemoryService.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;
import java.util.Optional;

public interface WorkingMemoryService {

    GroupPartition start(TaskIdentity identity, String groupId, String batchId,
                         int ordinal, int round, String writer, String taskText);

    void append(PartitionWrite write);

    Optional<GroupPartition> load(String taskId, String groupId);

    List<GroupPartition> loadAll(String taskId);

    TaskState merge(String taskId);

    TaskState finish(TaskIdentity identity, TaskStatus status, TaskOutcome outcome);

    Optional<ResumeView> restore(String taskId);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/working/DefaultWorkingMemoryService.java`:

```java
package com.xtfcg.orchestraresearch.memory.working;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.AppendResult;
import com.xtfcg.orchestraresearch.memory.storage.WorkingMemoryPartitionStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
public class DefaultWorkingMemoryService implements WorkingMemoryService {

    private final WorkingMemoryPartitionStore store;
    private final WorkingMemoryMerger merger;
    private final WorkingMemorySnapshotCache cache;
    private final WorkingMemoryProperties props;

    public DefaultWorkingMemoryService(WorkingMemoryPartitionStore store,
                                       WorkingMemoryMerger merger,
                                       WorkingMemorySnapshotCache cache,
                                       WorkingMemoryProperties props) {
        this.store = store;
        this.merger = merger;
        this.cache = cache;
        this.props = props;
    }

    @Override
    public GroupPartition start(TaskIdentity identity, String groupId, String batchId,
                                int ordinal, int round, String writer, String taskText) {
        require(identity != null && StrUtil.isNotBlank(identity.getTaskId()), "taskId is blank");
        require(StrUtil.isNotBlank(groupId), "groupId is blank");
        require(StrUtil.isNotBlank(writer), "writer is blank");

        var existing = store.find(identity.getTaskId(), groupId);
        if (existing.isPresent()) {
            if (!writer.equals(existing.get().getWriter())) {
                throw new IllegalStateException("single-writer violated for groupId " + groupId);
            }
            return existing.get();
        }
        if (store.count(identity.getTaskId()) >= Math.max(1, props.getMaxPartitions())) {
            throw new IllegalStateException("max partitions exceeded for task " + identity.getTaskId());
        }

        var state = PartialTaskState.builder();
        if (GroupIdAllocator.ROOT.equals(groupId)) {
            state.goal(taskText);
        }
        var partition = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId(identity.getConversationId())
                        .taskId(identity.getTaskId())
                        .groupId(groupId)
                        .build())
                .batchId(batchId)
                .ordinal(ordinal)
                .writer(writer)
                .round(round)
                .seq(1L)
                .status(PartitionStatus.RUNNING)
                .state(state.build())
                .updatedAt(System.currentTimeMillis())
                .build();
        store.save(partition);
        cache.invalidate(identity.getTaskId());
        return partition;
    }

    @Override
    public void append(PartitionWrite write) {
        if (write == null || StrUtil.isBlank(write.getTaskId()) || StrUtil.isBlank(write.getGroupId())) {
            return;
        }
        var existing = store.find(write.getTaskId(), write.getGroupId());
        if (existing.isEmpty()) {
            log.warn("工作记忆分区不存在，忽略写入（taskId={}, groupId={}）",
                    write.getTaskId(), write.getGroupId());
            return;
        }
        var current = existing.get();
        var accumulated = PartialTaskStateAccumulator.accumulate(
                current.getState(), write.getPartial(), props);
        var updated = GroupPartition.builder()
                .identity(current.getIdentity())
                .batchId(current.getBatchId())
                .ordinal(current.getOrdinal())
                .writer(current.getWriter())
                .round(current.getRound())
                .seq(write.getSeq())
                .status(PartitionStatus.RUNNING)
                .state(accumulated)
                .updatedAt(System.currentTimeMillis())
                .build();
        var result = store.append(write, updated);
        if (result == AppendResult.APPLIED) {
            cache.invalidate(write.getTaskId());
        } else {
            log.warn("工作记忆分区写入未生效: {}（taskId={}, groupId={}, seq={}）",
                    result, write.getTaskId(), write.getGroupId(), write.getSeq());
        }
    }

    @Override
    public Optional<GroupPartition> load(String taskId, String groupId) {
        return store.find(taskId, groupId);
    }

    @Override
    public List<GroupPartition> loadAll(String taskId) {
        return store.findAll(taskId);
    }

    @Override
    public TaskState merge(String taskId) {
        return snapshot(taskId)
                .map(TaskSnapshot::getMergedState)
                .orElseGet(() -> TaskState.builder().status(TaskStatus.RUNNING).build());
    }

    @Override
    public TaskState finish(TaskIdentity identity, TaskStatus status, TaskOutcome outcome) {
        require(identity != null && StrUtil.isNotBlank(identity.getTaskId()), "taskId is blank");
        if (status != TaskStatus.SUCCEEDED && status != TaskStatus.FAILED && status != TaskStatus.CANCELLED) {
            throw new IllegalArgumentException("finish requires a terminal status");
        }
        var taskId = identity.getTaskId();
        if (store.find(taskId, GroupIdAllocator.TERMINAL).isPresent()) {
            cache.invalidate(taskId);
            return merge(taskId);
        }
        var terminal = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId(identity.getConversationId())
                        .taskId(taskId)
                        .groupId(GroupIdAllocator.TERMINAL)
                        .build())
                .ordinal(Integer.MAX_VALUE)
                .round(Integer.MAX_VALUE)
                .writer("system")
                .seq(1L)
                .status(toPartitionStatus(status))
                .state(PartialTaskState.builder().build())
                .updatedAt(System.currentTimeMillis())
                .build();
        store.save(terminal);
        cache.invalidate(taskId);
        return merge(taskId);
    }

    @Override
    public Optional<ResumeView> restore(String taskId) {
        return snapshot(taskId)
                .filter(snapshot -> !snapshot.isFinished())
                .map(snapshot -> ResumeViewBuilder.build(snapshot.getMergedState()));
    }

    private Optional<TaskSnapshot> snapshot(String taskId) {
        if (StrUtil.isBlank(taskId)) {
            return Optional.empty();
        }
        var cached = cache.get(taskId);
        if (cached.isPresent()) {
            return cached;
        }
        var partitions = store.findAll(taskId);
        if (partitions.isEmpty()) {
            return Optional.empty();
        }
        var merged = merger.merge(partitions);
        var snapshot = TaskSnapshot.builder()
                .taskId(taskId)
                .mergedState(merged.getState())
                .finished(merged.getState().getStatus() == TaskStatus.SUCCEEDED)
                .updatedAt(merged.getState().getUpdatedAt())
                .build();
        cache.put(snapshot);
        return Optional.of(snapshot);
    }

    private static PartitionStatus toPartitionStatus(TaskStatus status) {
        return switch (status) {
            case SUCCEEDED -> PartitionStatus.COMPLETED;
            case FAILED -> PartitionStatus.FAILED;
            case CANCELLED -> PartitionStatus.CANCELLED;
            case RUNNING -> PartitionStatus.RUNNING;
        };
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=WorkingMemorySnapshotCacheTest,WorkingMemoryServiceContractTest,DefaultWorkingMemoryServiceTest test`

Expected: PASS（12 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/working src/test/java/com/xtfcg/orchestraresearch/memory/working
git commit -m "feat(memory): add working memory service with internal snapshot cache"
```

---

## Task 7（补充）：Planner 派发分区 groupId 断言

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/agent/node/PlannerNode.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/agent/node/PlannerParallelExecutionTest.java`

**Interfaces:**
- Produces: `PlannerNode.SubTaskNode.partitionGroupId`（Lombok getter/setter）；`generateNext` 为每个子任务生成唯一分区 ID；`executePendingSubTasks` 在派发前断言批内 ID 不重复。

- [x] **Step 1: 在 SubTaskNode 上生成分区 ID**

`generateNext` 中，`batchId = StrUtil.blankToDefault(groupId, null)`，`ordinal = subTaskChain.size()`：

```java
var partitionGroupId = batchId == null
        ? GroupIdAllocator.serial(ordinal)
        : GroupIdAllocator.parallel(batchId, ordinal);
```

`SubTaskNode` 增加字段：

```java
private String partitionGroupId;
```

- [x] **Step 2: 派发前断言**

`executePendingSubTasks` 形成 batch 后：

```java
var distinctPartitions = batch.stream().map(SubTaskNode::getPartitionGroupId).distinct().count();
if (distinctPartitions != batch.size()) {
    throw new IllegalStateException("partition groupId collision within batch: "
            + batch.stream().map(SubTaskNode::getPartitionGroupId).toList());
}
```

- [x] **Step 3: 测试**

`PlannerParallelExecutionTest` 新增：
- `parallelBatchMembersGetDistinctPartitionGroupIds`：并行批内 `partitionGroupId` 无重复且以 `g1#` 开头。
- `serialNodesGetDistinctPartitionGroupIds`：串行节点为 `solo#0`、`solo#1`。
- `duplicatePartitionGroupIdIsRejected`：手工制造重复 ID，派发前抛 `IllegalStateException`。

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=PlannerParallelExecutionTest,PlannerNodeTest test`

Expected: PASS。

---

## Final Verification

- [x] `mvn -q -DskipTests compile` → BUILD SUCCESS。
- [x] `mvn -q -Dtest=TaskStateJsonTest,WorkingMemoryPropertiesTest,GroupIdAllocatorTest,WorkingMemoryPartitionStoreTest,PartialTaskStateAccumulatorTest,WorkingMemoryMergerTest,ResumeViewBuilderTest,WorkingMemorySnapshotCacheTest,WorkingMemoryServiceContractTest,DefaultWorkingMemoryServiceTest,MigrationCheckTest test` → 全部 PASS。
- [x] `git status --short` → 只包含本阶段新增/修改文件。
- [x] 检查 `WorkingMemoryService` 接口没有任何方法返回 `TaskSnapshot`；`TaskSnapshot` 只存在于 `memory.working`。
- [x] 检查 `WorkingMemoryMerger` 不调用 LLM、不写存储。
- [x] 检查 `GroupIdAllocator.parallel(batchId, 0)` 与 `(batchId, 1)` 返回不同 ID。
