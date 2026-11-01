# 记忆模块 v2 第五阶段（长期记忆）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现长期记忆的写入、冲突裁决、审计、检索、删除与偏好存储：`memory_record` 单表承载语义/情景/审计，`user_preference` 独立非向量表承载用户偏好；本阶段只做存储与服务层，不接线 Agent、不改运行时读写路径。

**Architecture:** `LongTermMemoryStore` 用 JdbcTemplate 管理 `memory_record`（业务行 + `AUDIT` 行）与 DDL；`PreferenceStore` 管理 `user_preference`，审计仍写 `memory_record`。`SemanticConflictResolver` 是纯规则裁决（来源可信度 → 置信度 → 观察时间 → 保留当前值）；`DefaultLongTermMemoryService` 只接受已准入候选，写入与审计在同一事务内；`DefaultPreferenceService` 独立处理偏好；召回走嵌入端口 + SQL 可见性过滤 + 确定性排序 + token 上限裁剪，库/嵌入不可用时 `degraded=true` 降级为空。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Spring JDBC（JdbcTemplate）· PostgreSQL + pgvector · Lombok · Hutool JSON · JUnit 5 · Mockito · AssertJ

**执行状态：** Stage 5 已完成（2026-11-01），12 个 Task 全部提交；定向测试 89 个 + 上下文回归 2 个用例通过。

## Global Constraints

- Java 17；Spring Boot 3.5.14；Spring AI 1.1.2；沿用 Stage 1-4 已提交的 `memory.api` 契约。
- 长期记忆只有一张物理表 `memory_record`：`record_type` 为 `SEMANTIC | EPISODIC | AUDIT`；业务行 `status` 为 `ACTIVE | DELETED`，审计行 `status='AUDIT'`。
- 用户偏好只有一张非向量表 `user_preference`：无 `embedding` 字段、无向量索引、不参与 `recall`。
- 所有长期写入必须与审计写入在同一事务内（`@Transactional` 放在 Store 的组合写入方法上）；失败返回 `FAILED`，不留半条记录。
- 模型不能直接写长期记忆/偏好：`apply` 只接受 `accepted=true` 的 `AdmissionDecision`；未准入候选只能走 `auditRejection` 写 `REJECT` 审计。
- 冲突裁决是确定性的，不调用 LLM：来源可信度（`MemorySource.rank()`）→ 置信度 → 观察时间（`MemoryRecord.validFrom` ↔ `MemoryCandidate.observedAt`）→ 保留当前值。
- 读失败只降级：`find/query/audit` 返回空；`recall` 返回 `degraded=true` 的空结果；写失败返回 `FAILED`，不向调用方抛存储异常。
- 本阶段不接线 `TaskMemoryCoordinator` / Agent，不切换现有 `ResearchMemoryService` 的运行时读写，不做调试 REST（Stage 6/7）。
- 旧 `research_memory` 与 `CHAT:*` 的数据迁移留到 Stage 6（运行时切换时一次性迁移，避免本阶段迁移后旧路径继续写入造成双写分叉）。
- JSON 用 Hutool `JSONUtil`；时间戳统一 epoch millis；向量字面量统一走 `VectorLiterals.toVectorLiteral`。
- 注释与提交信息从简，提交信息用中文；每个 Task 一次提交。
- 只跑受影响的测试，不跑全量 `mvn test`。
- 工作目录：`D:\springcloud-demo\OrchestraResearch`；命令使用 Git Bash 语法。

## 本阶段不做

- Agent 接线、`TaskMemoryCoordinator` 实现、`ContextAssembler` 实现、记忆栅栏（Stage 6）。
- 切换 `ResearchMemoryService` / `ResearchMemoryStore` 的运行时读写，退役旧 `research_memory` 表（Stage 6）。
- 旧 `CHAT:*` 迁移、旧 `CHECKPOINT:*` 兼容（Stage 6）。
- 调试/演示 REST（Stage 7）；本阶段用单测覆盖冲突、审计、删除与偏好场景。
- 偏好 `ownerKey` 的 `userId` 入参：`apply` 当前只按 `default-owner` / `originConversationId` / `conversationId` 解析；Stage 6 传入 `userId` 后再切换。

## 后续阶段（不在本计划内）

| 阶段 | 交付物 | 依赖 |
|---|---|---|
| 6 | 上下文装配与 Agent 接线：`TaskMemoryCoordinator`、固定段顺序、偏好固定注入、记忆栅栏、`research_memory` / `CHAT:*` 迁移 | Stage 2-5 |
| 7 | 调试 REST、演示接口与测试 | Stage 2-6 |

---

## Task 1: 长期记忆 DTO 与契约对齐

**Files:**
- Modify: `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallQuery.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallHit.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallResult.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/WriteOutcome.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/WriteResult.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/DeleteOutcome.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/DeleteResult.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryQuery.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermQueryDtoJsonTest.java`

**Interfaces:**
- Produces:
  - `RecallQuery { query, conversationId, types, topK, minScore, maxChars }`
  - `RecallHit { type, id, memoryKey, value, score, confidence, source, updatedAt, evidence }`
  - `RecallResult { hits, omitted, degraded }`
  - `WriteOutcome { INSERTED, UPDATED, DUPLICATE, REJECTED_CONFLICT, REJECTED_POLICY, FAILED }`
  - `WriteResult { outcome, memoryId, version, auditId, reason }`
  - `DeleteOutcome { SOFT_DELETED, PURGED, NOT_FOUND }`
  - `DeleteResult { outcome, auditId, reason }`
  - `MemoryQuery { type, scope, ownerKey, memoryKey, keyword, limit, offset }`
- Consumes: `MemoryType`、`MemoryScope`、`MemorySource`、`EvidenceRef`、`MemoryStatus`。

- [x] **Step 1: 更新设计稿 §7.5**

In `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`，把 §7.5 的 `LongTermMemoryService` 接口块改为：

```text
LongTermMemoryService {
  RecallResult recall(RecallQuery query)
  WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision)
  Optional<MemoryRecord> get(MemoryType type, long id)
  List<MemoryRecord> query(MemoryQuery query)
  List<AuditEntry> audit(MemoryType type, long id)
  DeleteResult delete(MemoryType type, long id, String actor, String reason, boolean purge)
  Long auditRejection(MemoryCandidate candidate, AdmissionDecision decision)
}
```

在 `RecallQuery { ... }` 之后补：

```text
MemoryQuery { type, scope, ownerKey, memoryKey, keyword, limit, offset }
```

在 `WriteResult { ... }` 与 `DeleteResult { ... }` 之间补：

```text
WriteOutcome = INSERTED | UPDATED | DUPLICATE | REJECTED_CONFLICT | REJECTED_POLICY | FAILED
DeleteOutcome = SOFT_DELETED | PURGED | NOT_FOUND
```

在 §7.5 的契约列表末尾补实现约定：

```text
实现约定（Stage 5）：
- `recall` 只查 `SEMANTIC / EPISODIC`；`PREFERENCE` 一律过滤。`scope` 先按可见性过滤（`GLOBAL` + 当前 `CONVERSATION`），再按相似度、置信度、更新时间排序，最后受 `maxChars` 裁剪并标记 `omitted`。
- `apply` 只处理 `SEMANTIC / EPISODIC`；`PREFERENCE` 返回 `REJECTED_POLICY`，由 `PreferenceService` 处理。
- 长期写入与审计写入在同一事务内；审计行固定 `record_type='AUDIT'`、`status='AUDIT'`。
- `auditRejection` 为已裁决拒绝的候选补写 `REJECT` 审计：`memory_id` 可为空，用 `candidate_id` 关联；审计写失败只记日志，不影响主任务。
- `MemoryQuery.type` 为空表示语义/情景全部；`PREFERENCE` 查询返回空。
- 旧 `research_memory` 与 `CHAT:*` 迁移留到 Stage 6，本阶段不改运行时读写。
```

新增一节 `### 7.5.1 LongTermMaintenanceService`：

```text
CleanupReport cleanup()
```

并补契约：

```text
- 按 `long-term.episodic-retention-days` / `long-term.audit-retention-days` 清理过期情景记录与审计行。
- 清理本身必须在同一事务内写一条 `PURGE` 审计，注明清理条数；无删除时不写审计。
- 库不可用时返回全零报告，不抛出异常。
```

- [x] **Step 2: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermQueryDtoJsonTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LongTermQueryDtoJsonTest {

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE)
                .ref("msg-1")
                .quote("以后报告都用中文")
                .observedAt(1L)
                .build();
    }

    @Test
    void recallQueryAndResultRoundTrip() {
        var query = RecallQuery.builder()
                .query("新能源汽车市场")
                .conversationId("conv-1")
                .types(List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC))
                .topK(5)
                .minScore(0.55)
                .maxChars(4000)
                .build();

        var restoredQuery = JSONUtil.toBean(JSONUtil.toJsonStr(query), RecallQuery.class);
        assertThat(restoredQuery.getQuery()).isEqualTo("新能源汽车市场");
        assertThat(restoredQuery.getTypes()).containsExactly(MemoryType.SEMANTIC, MemoryType.EPISODIC);
        assertThat(restoredQuery.getTopK()).isEqualTo(5);
        assertThat(restoredQuery.getMinScore()).isEqualTo(0.55);
        assertThat(restoredQuery.getMaxChars()).isEqualTo(4000);

        var hit = RecallHit.builder()
                .type(MemoryType.SEMANTIC)
                .id(10L)
                .memoryKey("market.size")
                .value("2026 年销量增长 30%")
                .score(0.81)
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .updatedAt(2L)
                .evidence(List.of(evidence()))
                .build();
        var result = RecallResult.builder()
                .hits(List.of(hit))
                .omitted(true)
                .degraded(false)
                .build();

        var restoredResult = JSONUtil.toBean(JSONUtil.toJsonStr(result), RecallResult.class);
        assertThat(restoredResult.getHits()).hasSize(1);
        assertThat(restoredResult.getHits().get(0).getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(restoredResult.getHits().get(0).getMemoryKey()).isEqualTo("market.size");
        assertThat(restoredResult.getHits().get(0).getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
        assertThat(restoredResult.getHits().get(0).getEvidence()).hasSize(1);
        assertThat(restoredResult.isOmitted()).isTrue();
        assertThat(restoredResult.isDegraded()).isFalse();
    }

    @Test
    void writeAndDeleteResultsRoundTrip() {
        var write = WriteResult.builder()
                .outcome(WriteOutcome.UPDATED)
                .memoryId(10L)
                .version(2)
                .auditId(20L)
                .reason("冲突裁决：新值胜出")
                .build();

        var restoredWrite = JSONUtil.toBean(JSONUtil.toJsonStr(write), WriteResult.class);
        assertThat(restoredWrite.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        assertThat(restoredWrite.getMemoryId()).isEqualTo(10L);
        assertThat(restoredWrite.getVersion()).isEqualTo(2);
        assertThat(restoredWrite.getAuditId()).isEqualTo(20L);

        var delete = DeleteResult.builder()
                .outcome(DeleteOutcome.SOFT_DELETED)
                .auditId(21L)
                .reason("用户要求删除")
                .build();

        var restoredDelete = JSONUtil.toBean(JSONUtil.toJsonStr(delete), DeleteResult.class);
        assertThat(restoredDelete.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        assertThat(restoredDelete.getAuditId()).isEqualTo(21L);
    }

    @Test
    void memoryQueryRoundTrip() {
        var query = MemoryQuery.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .keyword("增长")
                .limit(20)
                .offset(10)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(query), MemoryQuery.class);
        assertThat(restored.getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(restored.getScope()).isEqualTo(MemoryScope.CONVERSATION);
        assertThat(restored.getOwnerKey()).isEqualTo("conv-1");
        assertThat(restored.getKeyword()).isEqualTo("增长");
        assertThat(restored.getLimit()).isEqualTo(20);
        assertThat(restored.getOffset()).isEqualTo(10);
    }
}
```

- [x] **Step 3: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=LongTermQueryDtoJsonTest test`

Expected: 编译失败，提示缺少 `RecallQuery` / `WriteResult` / `MemoryQuery` 等类型。

- [x] **Step 4: 写 DTO 与枚举**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallQuery.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 长期记忆召回请求：types 为空表示语义+情景；topK/minScore/maxChars 非正时用配置默认值。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecallQuery {

    private String query;
    private String conversationId;
    @Builder.Default
    private List<MemoryType> types = new ArrayList<>();
    private int topK;
    private double minScore;
    private int maxChars;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallHit.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 长期记忆召回命中：情景记忆的内容放在 value（取 summary 兜底）。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecallHit {

    private MemoryType type;
    private long id;
    private String memoryKey;
    private String value;
    private double score;
    private double confidence;
    private MemorySource source;
    private long updatedAt;
    @Builder.Default
    private List<EvidenceRef> evidence = new ArrayList<>();
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallResult.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 召回结果：omitted 表示因 maxChars 裁剪过内容；degraded 表示嵌入/存储不可用。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecallResult {

    @Builder.Default
    private List<RecallHit> hits = new ArrayList<>();
    private boolean omitted;
    private boolean degraded;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/WriteOutcome.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

/** 长期记忆写入结果枚举。 */
public enum WriteOutcome {
    INSERTED, UPDATED, DUPLICATE, REJECTED_CONFLICT, REJECTED_POLICY, FAILED
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/WriteResult.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 长期记忆写入结果。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WriteResult {

    private WriteOutcome outcome;
    private Long memoryId;
    private Integer version;
    private Long auditId;
    private String reason;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/DeleteOutcome.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

/** 长期记忆删除结果枚举。 */
public enum DeleteOutcome {
    SOFT_DELETED, PURGED, NOT_FOUND
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/DeleteResult.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 长期记忆删除结果。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DeleteResult {

    private DeleteOutcome outcome;
    private Long auditId;
    private String reason;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryQuery.java`:

```java
package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 长期记忆管理查询：type 为空表示语义+情景；PREFERENCE 不支持。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemoryQuery {

    private MemoryType type;
    private MemoryScope scope;
    private String ownerKey;
    private String memoryKey;
    private String keyword;
    @Builder.Default
    private int limit = 50;
    private int offset;
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=LongTermQueryDtoJsonTest test`

Expected: PASS（3 个测试）。

- [x] **Step 6: 提交**

```bash
git add docs/superpowers/specs/2026-10-18-memory-architecture-design.md src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallQuery.java src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallHit.java src/main/java/com/xtfcg/orchestraresearch/memory/api/RecallResult.java src/main/java/com/xtfcg/orchestraresearch/memory/api/WriteOutcome.java src/main/java/com/xtfcg/orchestraresearch/memory/api/WriteResult.java src/main/java/com/xtfcg/orchestraresearch/memory/api/DeleteOutcome.java src/main/java/com/xtfcg/orchestraresearch/memory/api/DeleteResult.java src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryQuery.java src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermQueryDtoJsonTest.java
git commit -m "feat(memory): 新增长期记忆查询与写入契约"
```

---

## Task 2: 长期记忆与偏好配置

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/config/LongTermMemoryProperties.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/config/PreferenceProperties.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`
- Modify: `src/main/resources/application.yaml`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/config/LongTermMemoryPropertiesTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/config/PreferencePropertiesTest.java`

**Interfaces:**
- Produces:
  - `LongTermMemoryProperties` getters：`enabled=true`、`recallTopK=5`、`minScore=0.55`、`maxSummaryChars=800`、`episodicRetentionDays=180`、`auditRetentionDays=365`。
  - `PreferenceProperties` getters：`enabled=true`、`defaultOwner=""`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/config/LongTermMemoryPropertiesTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class LongTermMemoryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(LongTermMemoryProperties.class);
            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getRecallTopK()).isEqualTo(5);
            assertThat(props.getMinScore()).isEqualTo(0.55);
            assertThat(props.getMaxSummaryChars()).isEqualTo(800);
            assertThat(props.getEpisodicRetentionDays()).isEqualTo(180);
            assertThat(props.getAuditRetentionDays()).isEqualTo(365);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.long-term.enabled=false",
                        "xtfcg.ai.memory.long-term.recall-top-k=9",
                        "xtfcg.ai.memory.long-term.episodic-retention-days=30",
                        "xtfcg.ai.memory.long-term.audit-retention-days=90")
                .run(context -> {
                    var props = context.getBean(LongTermMemoryProperties.class);
                    assertThat(props.isEnabled()).isFalse();
                    assertThat(props.getRecallTopK()).isEqualTo(9);
                    assertThat(props.getEpisodicRetentionDays()).isEqualTo(30);
                    assertThat(props.getAuditRetentionDays()).isEqualTo(90);
                });
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/config/PreferencePropertiesTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PreferencePropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(PreferenceProperties.class);
            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getDefaultOwner()).isEmpty();
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.preference.enabled=false",
                        "xtfcg.ai.memory.preference.default-owner=single-user")
                .run(context -> {
                    var props = context.getBean(PreferenceProperties.class);
                    assertThat(props.isEnabled()).isFalse();
                    assertThat(props.getDefaultOwner()).isEqualTo("single-user");
                });
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=LongTermMemoryPropertiesTest,PreferencePropertiesTest test`

Expected: 编译失败，提示缺少 `LongTermMemoryProperties` / `PreferenceProperties`。

- [x] **Step 3: 写配置类并注册 Bean**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/config/LongTermMemoryProperties.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

/** 长期记忆读写与保留期配置（继承现有 long-term 块的 enabled/min-score/max-summary-chars）。 */
@Data
public class LongTermMemoryProperties {

    private boolean enabled = true;
    private int recallTopK = 5;
    private double minScore = 0.55;
    private int maxSummaryChars = 800;
    private int episodicRetentionDays = 180;
    private int auditRetentionDays = 365;
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/config/PreferenceProperties.java`:

```java
package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

/** 用户偏好配置：default-owner 为空时 GLOBAL 偏好回退 conversationId。 */
@Data
public class PreferenceProperties {

    private boolean enabled = true;
    private String defaultOwner = "";
}
```

Modify `src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java`，在 `promotionProperties()` 之后加：

```java
    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.long-term")
    public LongTermMemoryProperties longTermMemoryProperties() {
        return new LongTermMemoryProperties();
    }

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.preference")
    public PreferenceProperties preferenceProperties() {
        return new PreferenceProperties();
    }
```

- [x] **Step 4: 加 yaml 配置**

在 `src/main/resources/application.yaml` 的 `xtfcg.ai.memory.long-term` 块补三项（保留现有 `top-k` 给旧 `ResearchMemoryService`）：

```yaml
      long-term:
        enabled: true           # 长期记忆（研究结论沉淀 + 规划前检索注入）总开关
        top-k: 3                # 旧 ResearchMemoryService 使用；Stage 6 退役
        min-score: 0.55         # 检索相似度下限，旧服务与新召回共用
        max-summary-chars: 800  # 单条记忆摘要的最大字符数
        recall-top-k: 5         # 新长期记忆召回条数上限
        episodic-retention-days: 180  # 情景记忆保留期
        audit-retention-days: 365     # 审计保留期
      preference:
        enabled: true           # 用户偏好总开关
        default-owner: ""       # 单用户部署兜底归属；留空时 GLOBAL 偏好回退 conversationId
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=LongTermMemoryPropertiesTest,PreferencePropertiesTest test`

Expected: PASS（4 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/config/LongTermMemoryProperties.java src/main/java/com/xtfcg/orchestraresearch/memory/config/PreferenceProperties.java src/main/java/com/xtfcg/orchestraresearch/memory/config/MemoryConfig.java src/main/resources/application.yaml src/test/java/com/xtfcg/orchestraresearch/memory/config/LongTermMemoryPropertiesTest.java src/test/java/com/xtfcg/orchestraresearch/memory/config/PreferencePropertiesTest.java
git commit -m "feat(memory): 新增长期记忆与偏好配置"
```

---

## Task 3: memory_record 写入存储（DDL + 当前记录 CRUD + 审计）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/AuditSql.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreWriteTest.java`

**Interfaces:**
- Produces:
  - `LongTermMemoryStore.isAvailable(): boolean`
  - `findActiveSemantic(MemoryScope, String ownerKey, String memoryKey): Optional<MemoryRecord>`
  - `findEpisodicByTaskId(String taskId): Optional<MemoryRecord>`
  - `findById(MemoryType, long id): Optional<MemoryRecord>`
  - `insertRecordWithAudit(MemoryRecord, float[] embedding, AuditEntry): MemoryRecord`
  - `updateRecordWithAudit(MemoryRecord, float[] embedding, AuditEntry): boolean`
  - `softDeleteRecordWithAudit(long id, long deletedAt, AuditEntry): boolean`
  - `purgeRecordWithAudit(long id, AuditEntry): boolean`
  - `insertAudit(AuditEntry): long`
  - `AuditSql.insert(JdbcTemplate, AuditEntry): long`（包内可见）
- Consumes: `MemoryRecord`、`AuditEntry`、`MemoryQuery`（Task 1）、`VectorLiterals`、`VectorStoreConfig.EmbeddingModelConfig`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreWriteTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class LongTermMemoryStoreWriteTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
    }

    private static MemoryRecord record() {
        return MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .taskId("task-1")
                .conversationId("conv-1")
                .goal("调研新能源汽车")
                .value("2026 年销量增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.TOOL_RESULT).ref("s1").observedAt(1L).build()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(1000L)
                .updatedAt(2000L)
                .build();
    }

    private static AuditEntry audit(AuditAction action) {
        return AuditEntry.builder()
                .memoryType(MemoryType.SEMANTIC)
                .memoryId(10L)
                .candidateId("cand-1")
                .memoryKey("market.size")
                .action(action)
                .oldValue("旧值")
                .newValue("新值")
                .decisionFactors(AuditEntry.DecisionFactors.builder()
                        .sourceCredibility(4).confidence(0.9).observedAt(1000L).evidenceCount(1).build())
                .reason("测试")
                .actor("system")
                .createdAt(3000L)
                .build();
    }

    private ResultSet recordRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(10L);
        when(rs.getString("record_type")).thenReturn("SEMANTIC");
        when(rs.getString("scope")).thenReturn("CONVERSATION");
        when(rs.getString("owner_key")).thenReturn("conv-1");
        when(rs.getString("memory_key")).thenReturn("market.size");
        when(rs.getString("task_id")).thenReturn("task-1");
        when(rs.getString("conversation_id")).thenReturn("conv-1");
        when(rs.getString("goal")).thenReturn("调研新能源汽车");
        when(rs.getString("value")).thenReturn("2026 年销量增长 30%");
        when(rs.getString("summary")).thenReturn("增长 30%");
        when(rs.getString("outcome")).thenReturn("SUCCEEDED");
        when(rs.getDouble("confidence")).thenReturn(0.9);
        when(rs.getString("source")).thenReturn("VERIFIED_TOOL");
        when(rs.getString("evidence")).thenReturn("[{\"kind\":\"TOOL_RESULT\",\"ref\":\"s1\",\"observedAt\":1}]");
        when(rs.getString("artifact_refs")).thenReturn("[]");
        when(rs.getInt("version")).thenReturn(1);
        when(rs.getString("status")).thenReturn("ACTIVE");
        when(rs.getTimestamp("valid_from")).thenReturn(new Timestamp(1000L));
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(2000L));
        when(rs.getTimestamp("deleted_at")).thenReturn(null);
        when(rs.getTimestamp("expires_at")).thenReturn(null);
        return rs;
    }

    @Test
    void initSchemaCreatesMemoryRecordAndIndexes() {
        store.initSchema();

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeast(6)).execute(sqlCaptor.capture());
        var allSql = String.join("\n", sqlCaptor.getAllValues());
        assertThat(allSql).contains("CREATE TABLE IF NOT EXISTS memory_record")
                .contains("uq_memory_record_semantic")
                .contains("uq_memory_record_episodic")
                .contains("idx_memory_record_query")
                .contains("idx_memory_record_audit")
                .contains("idx_memory_record_embedding_hnsw");
        assertThat(store.isAvailable()).isTrue();
    }

    @Test
    void insertRecordWithAuditReturnsIdAndWritesAudit() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(10L, 20L);

        var audit = audit(AuditAction.INSERT);
        var inserted = store.insertRecordWithAudit(record(), new float[]{0.1f, 0.2f}, audit);

        assertThat(inserted.getId()).isEqualTo(10L);
        assertThat(audit.getMemoryId()).isEqualTo(10L);
        assertThat(audit.getAuditId()).isEqualTo(20L);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate, times(2)).queryForObject(sqlCaptor.capture(), eq(Long.class), argsCaptor.capture());
        assertThat(sqlCaptor.getAllValues().get(0)).contains("INSERT INTO memory_record")
                .contains("?::jsonb").contains("?::vector").contains("RETURNING id");
        assertThat(sqlCaptor.getAllValues().get(1)).contains("'AUDIT'")
                .contains("'AUDIT', ?").contains("RETURNING id");
        assertThat(argsCaptor.getAllValues().get(0)).contains("[0.100000,0.200000]");
    }

    @Test
    void updateRecordWithAuditWritesAuditWhenRowUpdated() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(21L);

        var audit = audit(AuditAction.UPDATE);
        assertThat(store.updateRecordWithAudit(record(), new float[]{0.3f}, audit)).isTrue();

        assertThat(audit.getMemoryId()).isEqualTo(10L);
        assertThat(audit.getAuditId()).isEqualTo(21L);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("UPDATE memory_record SET")
                .contains("version=?").contains("embedding=?::vector")
                .contains("status='ACTIVE'");
    }

    @Test
    void updateRecordWithAuditReturnsFalseWhenNoRow() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(0);

        assertThat(store.updateRecordWithAudit(record(), new float[]{0.3f}, audit(AuditAction.UPDATE))).isFalse();
        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Long.class), any(Object[].class));
    }

    @Test
    void softDeleteAndPurgeWriteAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(31L, 32L);

        var soft = audit(AuditAction.DELETE);
        var purge = audit(AuditAction.PURGE);
        assertThat(store.softDeleteRecordWithAudit(10L, 4000L, soft)).isTrue();
        assertThat(store.purgeRecordWithAudit(10L, purge)).isTrue();

        assertThat(soft.getAuditId()).isEqualTo(31L);
        assertThat(purge.getAuditId()).isEqualTo(32L);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(2)).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getAllValues().get(0)).contains("SET status='DELETED'")
                .contains("deleted_at=?");
        assertThat(sqlCaptor.getAllValues().get(1)).contains("DELETE FROM memory_record");
    }

    @Test
    @SuppressWarnings("unchecked")
    void findActiveSemanticMapsRecord() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<MemoryRecord> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(recordRow(), 0));
                });

        var found = store.findActiveSemantic(MemoryScope.CONVERSATION, "conv-1", "market.size");

        assertThat(found).isPresent();
        assertThat(found.get().getId()).isEqualTo(10L);
        assertThat(found.get().getRecordType()).isEqualTo(MemoryRecordType.SEMANTIC);
        assertThat(found.get().getSource()).isEqualTo(MemorySource.VERIFIED_TOOL);
        assertThat(found.get().getEvidence()).hasSize(1);
        assertThat(found.get().getValidFrom()).isEqualTo(1000L);
        assertThat(found.get().getUpdatedAt()).isEqualTo(2000L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findEpisodicByTaskIdAndFindById() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<MemoryRecord> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(recordRow(), 0));
                });

        assertThat(store.findEpisodicByTaskId("task-1")).isPresent();
        assertThat(store.findById(MemoryType.SEMANTIC, 10L)).isPresent();
        assertThat(store.findById(MemoryType.PREFERENCE, 10L)).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void readFailureDegradesToEmpty() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(store.findActiveSemantic(MemoryScope.CONVERSATION, "conv-1", "k")).isEmpty();
        assertThat(store.findEpisodicByTaskId("task-1")).isEmpty();
        assertThat(store.findById(MemoryType.SEMANTIC, 1L)).isEmpty();
    }

    @Test
    void writeFailurePropagates() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThatThrownBy(() -> store.insertRecordWithAudit(record(), new float[]{0.1f}, audit(AuditAction.INSERT)))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=LongTermMemoryStoreWriteTest test`

Expected: 编译失败，提示缺少 `LongTermMemoryStore` / `AuditSql`。

- [x] **Step 3: 写 AuditSql**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/storage/AuditSql.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.AuditEntry;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;

/**
 * memory_record 审计行的公共 SQL：长期记忆与用户偏好共用同一张表的 AUDIT 行。
 */
final class AuditSql {

    private AuditSql() {
    }

    static long insert(JdbcTemplate jdbcTemplate, AuditEntry entry) {
        var sql = """
                INSERT INTO memory_record (record_type, memory_type, memory_key, decision_factors,
                  status, action, memory_id, candidate_id, old_value, new_value, reason, actor, created_at)
                VALUES ('AUDIT', ?, ?, ?::jsonb, 'AUDIT', ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id""";
        var createdAt = entry.getCreatedAt() > 0 ? entry.getCreatedAt() : System.currentTimeMillis();
        var id = jdbcTemplate.queryForObject(sql, Long.class,
                enumName(entry.getMemoryType()),
                entry.getMemoryKey(),
                json(entry.getDecisionFactors()),
                enumName(entry.getAction()),
                entry.getMemoryId(),
                entry.getCandidateId(),
                entry.getOldValue(),
                entry.getNewValue(),
                entry.getReason(),
                entry.getActor(),
                new Timestamp(createdAt));
        var auditId = id == null ? 0L : id;
        entry.setAuditId(auditId);
        return auditId;
    }

    static String json(Object value) {
        return value == null ? null : JSONUtil.toJsonStr(value);
    }

    static String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
```

- [x] **Step 4: 写 LongTermMemoryStore（写入部分）**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.VectorLiterals;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 长期记忆单表存储：业务行与 AUDIT 行同在 memory_record；写业务行与写审计在同一事务内。
 * 读失败降级为空，写失败向上抛（由服务层转 FAILED）。
 */
@Slf4j
@Repository
public class LongTermMemoryStore {

    static final String TABLE = "memory_record";
    private static final RowMapper<MemoryRecord> RECORD_MAPPER = LongTermMemoryStore::mapRecord;

    private final JdbcTemplate jdbcTemplate;
    private final VectorStoreConfig.EmbeddingModelConfig embeddingConfig;

    private volatile boolean available = false;
    private final AtomicBoolean degradedLogged = new AtomicBoolean(false);

    public LongTermMemoryStore(JdbcTemplate jdbcTemplate,
                               VectorStoreConfig.EmbeddingModelConfig embeddingConfig) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingConfig = embeddingConfig;
    }

    @PostConstruct
    public void initSchema() {
        var dims = embeddingConfig.getDimensions();
        try {
            // 与 PgVectorRepository 各自幂等创建扩展：Bean 初始化顺序不保证，避免先建表时缺 vector 类型
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute(StrUtil.format("""
                    CREATE TABLE IF NOT EXISTS {} (
                      id BIGSERIAL PRIMARY KEY,
                      record_type VARCHAR(16) NOT NULL,
                      memory_type VARCHAR(16),
                      scope VARCHAR(16),
                      owner_key VARCHAR(128),
                      memory_key VARCHAR(256),
                      task_id VARCHAR(128),
                      conversation_id VARCHAR(128),
                      goal TEXT,
                      value TEXT,
                      summary TEXT,
                      outcome VARCHAR(16),
                      confidence DOUBLE PRECISION,
                      source VARCHAR(32),
                      evidence JSONB,
                      artifact_refs JSONB,
                      decision_factors JSONB,
                      status VARCHAR(16) NOT NULL,
                      version INT NOT NULL DEFAULT 1,
                      valid_from TIMESTAMPTZ,
                      updated_at TIMESTAMPTZ,
                      deleted_at TIMESTAMPTZ,
                      expires_at TIMESTAMPTZ,
                      embedding vector({}),
                      action VARCHAR(16),
                      memory_id BIGINT,
                      candidate_id VARCHAR(128),
                      old_value TEXT,
                      new_value TEXT,
                      reason TEXT,
                      actor VARCHAR(64),
                      created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                    )""", TABLE, dims));
            jdbcTemplate.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_record_semantic
                    ON memory_record (scope, owner_key, memory_key)
                    WHERE record_type='SEMANTIC' AND status='ACTIVE'""");
            jdbcTemplate.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_record_episodic
                    ON memory_record (task_id)
                    WHERE record_type='EPISODIC' AND status='ACTIVE'""");
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_memory_record_query
                    ON memory_record (record_type, status, scope, updated_at)""");
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_memory_record_audit
                    ON memory_record (memory_type, memory_id, created_at)
                    WHERE record_type='AUDIT'""");
            try {
                jdbcTemplate.execute(StrUtil.format("""
                        CREATE INDEX IF NOT EXISTS idx_memory_record_embedding_hnsw
                        ON {} USING hnsw (embedding vector_cosine_ops)
                        WHERE record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE' AND embedding IS NOT NULL""",
                        TABLE));
            } catch (DataAccessException e) {
                log.warn("长期记忆 HNSW 索引创建失败（不影响功能，仅检索变慢）: {}", e.getMessage());
            }
            this.available = true;
            log.info("长期记忆表初始化成功（dimensions={}）", dims);
        } catch (DataAccessException e) {
            this.available = false;
            log.warn("长期记忆表初始化失败，长期记忆降级不可用（应用照常运行）: {}", e.getMessage());
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    public Optional<MemoryRecord> findActiveSemantic(MemoryScope scope, String ownerKey, String memoryKey) {
        if (!isAvailable() || scope == null || StrUtil.isBlank(ownerKey) || StrUtil.isBlank(memoryKey)) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record
                WHERE record_type='SEMANTIC' AND status='ACTIVE'
                  AND scope = ? AND owner_key = ? AND memory_key = ?
                ORDER BY updated_at DESC LIMIT 1""";
        return queryOne(sql, scope.name(), ownerKey, memoryKey);
    }

    public Optional<MemoryRecord> findEpisodicByTaskId(String taskId) {
        if (!isAvailable() || StrUtil.isBlank(taskId)) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record
                WHERE record_type='EPISODIC' AND status='ACTIVE' AND task_id = ?
                ORDER BY updated_at DESC LIMIT 1""";
        return queryOne(sql, taskId);
    }

    public Optional<MemoryRecord> findById(MemoryType type, long id) {
        if (!isAvailable() || type == null || type == MemoryType.PREFERENCE || id <= 0) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record WHERE id = ? AND record_type = ? LIMIT 1""";
        return queryOne(sql, id, type.name());
    }

    @Transactional
    public MemoryRecord insertRecordWithAudit(MemoryRecord record, float[] embedding, AuditEntry audit) {
        var id = insertRecord(record, embedding);
        record.setId(id);
        audit.setMemoryId(id);
        audit.setAuditId(insertAudit(audit));
        return record;
    }

    @Transactional
    public boolean updateRecordWithAudit(MemoryRecord record, float[] embedding, AuditEntry audit) {
        var sql = """
                UPDATE memory_record SET
                  task_id=?, conversation_id=?, goal=?, value=?, summary=?, outcome=?, confidence=?, source=?,
                  evidence=?::jsonb, artifact_refs=?::jsonb, version=?, valid_from=?, updated_at=?,
                  expires_at=?, embedding=?::vector
                WHERE id=? AND record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE'""";
        var rows = jdbcTemplate.update(sql,
                record.getTaskId(),
                record.getConversationId(),
                record.getGoal(),
                record.getValue(),
                record.getSummary(),
                enumName(record.getOutcome()),
                record.getConfidence(),
                enumName(record.getSource()),
                json(record.getEvidence()),
                json(record.getArtifactRefs()),
                record.getVersion(),
                timestamp(record.getValidFrom()),
                timestamp(record.getUpdatedAt()),
                nullableTimestamp(record.getExpiresAt()),
                embedding == null ? null : VectorLiterals.toVectorLiteral(embedding),
                record.getId());
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(record.getId());
        audit.setAuditId(insertAudit(audit));
        return true;
    }

    @Transactional
    public boolean softDeleteRecordWithAudit(long id, long deletedAt, AuditEntry audit) {
        var rows = jdbcTemplate.update("""
                UPDATE memory_record SET status='DELETED', deleted_at=?
                WHERE id=? AND record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE'""",
                timestamp(deletedAt), id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(insertAudit(audit));
        return true;
    }

    @Transactional
    public boolean purgeRecordWithAudit(long id, AuditEntry audit) {
        var rows = jdbcTemplate.update("""
                DELETE FROM memory_record
                WHERE id=? AND record_type IN ('SEMANTIC','EPISODIC')""", id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(insertAudit(audit));
        return true;
    }

    public long insertAudit(AuditEntry audit) {
        return AuditSql.insert(jdbcTemplate, audit);
    }

    private long insertRecord(MemoryRecord record, float[] embedding) {
        var sql = """
                INSERT INTO memory_record (
                  record_type, scope, owner_key, memory_key, task_id, conversation_id, goal, value, summary,
                  outcome, confidence, source, evidence, artifact_refs, status, version, valid_from, updated_at,
                  expires_at, embedding)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?::vector)
                RETURNING id""";
        var id = jdbcTemplate.queryForObject(sql, Long.class,
                enumName(record.getRecordType()),
                record.getScope() == null ? null : record.getScope().name(),
                record.getOwnerKey(),
                record.getMemoryKey(),
                record.getTaskId(),
                record.getConversationId(),
                record.getGoal(),
                record.getValue(),
                record.getSummary(),
                enumName(record.getOutcome()),
                record.getConfidence(),
                enumName(record.getSource()),
                json(record.getEvidence()),
                json(record.getArtifactRefs()),
                record.getStatus() == null ? MemoryStatus.ACTIVE.name() : record.getStatus().name(),
                record.getVersion() <= 0 ? 1 : record.getVersion(),
                timestamp(record.getValidFrom()),
                timestamp(record.getUpdatedAt()),
                nullableTimestamp(record.getExpiresAt()),
                embedding == null ? null : VectorLiterals.toVectorLiteral(embedding));
        return id == null ? 0L : id;
    }

    private Optional<MemoryRecord> queryOne(String sql, Object... args) {
        try {
            var rows = jdbcTemplate.query(sql, RECORD_MAPPER, args);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
        } catch (DataAccessException e) {
            log.warn("长期记忆读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("read");
            return Optional.empty();
        }
    }

    private static MemoryRecord mapRecord(ResultSet rs, int rowNum) throws SQLException {
        return MemoryRecord.builder()
                .id(rs.getLong("id"))
                .recordType(enumOf(MemoryRecordType.class, rs.getString("record_type")))
                .scope(enumOf(MemoryScope.class, rs.getString("scope")))
                .ownerKey(rs.getString("owner_key"))
                .memoryKey(rs.getString("memory_key"))
                .taskId(rs.getString("task_id"))
                .conversationId(rs.getString("conversation_id"))
                .goal(rs.getString("goal"))
                .value(rs.getString("value"))
                .summary(rs.getString("summary"))
                .outcome(enumOf(TaskStatus.class, rs.getString("outcome")))
                .confidence(rs.getDouble("confidence"))
                .source(enumOf(MemorySource.class, rs.getString("source")))
                .evidence(readEvidence(rs.getString("evidence")))
                .artifactRefs(readStrings(rs.getString("artifact_refs")))
                .version(rs.getInt("version"))
                .status(enumOf(MemoryStatus.class, rs.getString("status")))
                .validFrom(epoch(rs.getTimestamp("valid_from")))
                .updatedAt(epoch(rs.getTimestamp("updated_at")))
                .deletedAt(nullableEpoch(rs.getTimestamp("deleted_at")))
                .expiresAt(nullableEpoch(rs.getTimestamp("expires_at")))
                .build();
    }

    static List<EvidenceRef> readEvidence(String json) {
        if (StrUtil.isBlank(json)) {
            return List.of();
        }
        try {
            return JSONUtil.toList(json, EvidenceRef.class);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    static List<String> readStrings(String json) {
        if (StrUtil.isBlank(json)) {
            return List.of();
        }
        try {
            return JSONUtil.toList(json, String.class);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        if (StrUtil.isBlank(value)) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static String json(Object value) {
        return value == null ? null : JSONUtil.toJsonStr(value);
    }

    private static long epoch(Timestamp timestamp) {
        return timestamp == null ? 0L : timestamp.getTime();
    }

    private static Long nullableEpoch(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.getTime();
    }

    private static Timestamp timestamp(long millis) {
        return new Timestamp(millis);
    }

    private static Timestamp nullableTimestamp(Long millis) {
        return millis == null ? null : new Timestamp(millis);
    }

    private void degradeOnce(String op) {
        if (degradedLogged.compareAndSet(false, true)) {
            log.warn("长期记忆库不可用，读操作（{}）降级返回空结果", op);
        }
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=LongTermMemoryStoreWriteTest test`

Expected: PASS（9 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/storage/AuditSql.java src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreWriteTest.java
git commit -m "feat(memory): 新增长期记忆单表存储与审计写入"
```

---

## Task 4: memory_record 读取存储（管理查询 + 召回 + 审计读取）

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreReadTest.java`

**Interfaces:**
- Produces:
  - `findAudit(MemoryType memoryType, long memoryId): List<AuditEntry>`
  - `query(MemoryQuery query): List<MemoryRecord>`
  - `recall(float[] queryVector, RecallQuery query): List<RecallHit>`
- Consumes: Task 3 的 `LongTermMemoryStore`、Task 1 的 `RecallQuery` / `RecallHit` / `MemoryQuery`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreReadTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LongTermMemoryStoreReadTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
    }

    private ResultSet recordRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(10L);
        when(rs.getString("record_type")).thenReturn("SEMANTIC");
        when(rs.getString("scope")).thenReturn("CONVERSATION");
        when(rs.getString("owner_key")).thenReturn("conv-1");
        when(rs.getString("memory_key")).thenReturn("market.size");
        when(rs.getString("task_id")).thenReturn("task-1");
        when(rs.getString("conversation_id")).thenReturn("conv-1");
        when(rs.getString("goal")).thenReturn("调研新能源汽车");
        when(rs.getString("value")).thenReturn("2026 年销量增长 30%");
        when(rs.getString("summary")).thenReturn("增长 30%");
        when(rs.getString("outcome")).thenReturn("SUCCEEDED");
        when(rs.getDouble("confidence")).thenReturn(0.9);
        when(rs.getString("source")).thenReturn("VERIFIED_TOOL");
        when(rs.getString("evidence")).thenReturn("[]");
        when(rs.getString("artifact_refs")).thenReturn("[]");
        when(rs.getInt("version")).thenReturn(1);
        when(rs.getString("status")).thenReturn("ACTIVE");
        when(rs.getTimestamp("valid_from")).thenReturn(new Timestamp(1000L));
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(2000L));
        when(rs.getTimestamp("deleted_at")).thenReturn(null);
        when(rs.getTimestamp("expires_at")).thenReturn(null);
        return rs;
    }

    private ResultSet hitRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(10L);
        when(rs.getString("record_type")).thenReturn("SEMANTIC");
        when(rs.getString("memory_key")).thenReturn("market.size");
        when(rs.getString("hit_value")).thenReturn("2026 年销量增长 30%");
        when(rs.getDouble("score")).thenReturn(0.81);
        when(rs.getDouble("confidence")).thenReturn(0.9);
        when(rs.getString("source")).thenReturn("VERIFIED_TOOL");
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(2000L));
        when(rs.getString("evidence")).thenReturn("[]");
        return rs;
    }

    private ResultSet auditRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(20L);
        when(rs.getString("memory_type")).thenReturn("SEMANTIC");
        when(rs.getLong("memory_id")).thenReturn(10L);
        when(rs.getString("candidate_id")).thenReturn("cand-1");
        when(rs.getString("memory_key")).thenReturn("market.size");
        when(rs.getString("action")).thenReturn("UPDATE");
        when(rs.getString("old_value")).thenReturn("旧值");
        when(rs.getString("new_value")).thenReturn("新值");
        when(rs.getString("decision_factors"))
                .thenReturn("{\"sourceCredibility\":4,\"confidence\":0.9,\"observedAt\":1000,\"evidenceCount\":1}");
        when(rs.getString("reason")).thenReturn("冲突裁决");
        when(rs.getString("actor")).thenReturn("system");
        when(rs.getTimestamp("created_at")).thenReturn(new Timestamp(3000L));
        return rs;
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryBuildsFiltersAndMapsRecords() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<MemoryRecord> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(recordRow(), 0));
                });

        var query = MemoryQuery.builder()
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .keyword("增长")
                .limit(20)
                .offset(10)
                .build();

        var rows = store.query(query);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getMemoryKey()).isEqualTo("market.size");

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("record_type IN ('SEMANTIC','EPISODIC')")
                .contains("status='ACTIVE'")
                .contains("record_type=?")
                .contains("scope=?")
                .contains("owner_key=?")
                .contains("memory_key=?")
                .contains("value ILIKE ?")
                .contains("ORDER BY updated_at DESC LIMIT ? OFFSET ?");
        assertThat(argsCaptor.getValue()).containsExactly(
                "SEMANTIC", "CONVERSATION", "conv-1", "market.size",
                "%增长%", "%增长%", "%增长%", 20, 10);
    }

    @Test
    void queryReturnsEmptyForPreference() {
        assertThat(store.query(MemoryQuery.builder().type(MemoryType.PREFERENCE).build())).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryDegradesToEmptyWhenUnavailable() {
        ReflectionTestUtils.setField(store, "available", false);

        assertThat(store.query(MemoryQuery.builder().build())).isEmpty();
        verify(jdbcTemplate, org.mockito.Mockito.never())
                .query(anyString(), any(RowMapper.class), any(Object[].class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallFiltersTypesVisibilityAndMapsHits() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<RecallHit> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(hitRow(), 0));
                });
        var query = RecallQuery.builder()
                .query("新能源汽车")
                .conversationId("conv-1")
                .types(List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC))
                .topK(5)
                .minScore(0.55)
                .build();

        var hits = store.recall(new float[]{0.1f, 0.2f}, query);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(hits.get(0).getValue()).isEqualTo("2026 年销量增长 30%");
        assertThat(hits.get(0).getScore()).isEqualTo(0.81);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("COALESCE(value, summary) AS hit_value")
                .contains("record_type IN (?,?)")
                .contains("status='ACTIVE' AND embedding IS NOT NULL")
                .contains("AND (scope='GLOBAL' OR (scope='CONVERSATION' AND owner_key=?))")
                .contains("ORDER BY embedding <=> ?::vector LIMIT ?");
        assertThat(argsCaptor.getValue()).hasSize(8);
        assertThat(argsCaptor.getValue()[0]).isEqualTo("[0.100000,0.200000]");
        assertThat(argsCaptor.getValue()[1]).isEqualTo("SEMANTIC");
        assertThat(argsCaptor.getValue()[2]).isEqualTo("EPISODIC");
        assertThat(argsCaptor.getValue()[4]).isEqualTo(0.55);
        assertThat(argsCaptor.getValue()[5]).isEqualTo("conv-1");
        assertThat(argsCaptor.getValue()[7]).isEqualTo(5);
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallWithoutConversationOnlyQueriesGlobal() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        var query = RecallQuery.builder()
                .query("新能源汽车")
                .types(List.of(MemoryType.SEMANTIC))
                .topK(3).minScore(0.5).build();

        store.recall(new float[]{0.1f}, query);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue()).contains("AND scope='GLOBAL'")
                .doesNotContain("owner_key=?");
        assertThat(argsCaptor.getValue()).hasSize(6);
    }

    @Test
    @SuppressWarnings("unchecked")
    void recallReturnsEmptyWhenOnlyPreferenceRequested() {
        var query = RecallQuery.builder()
                .query("新能源汽车")
                .types(List.of(MemoryType.PREFERENCE))
                .build();

        assertThat(store.recall(new float[]{0.1f}, query)).isEmpty();
        verify(jdbcTemplate, org.mockito.Mockito.never())
                .query(anyString(), any(RowMapper.class), any(Object[].class));
    }

    @Test
    void recallThrowsWhenUnavailableOrDbFails() {
        ReflectionTestUtils.setField(store, "available", false);
        assertThatThrownBy(() -> store.recall(new float[]{0.1f}, RecallQuery.builder().build()))
                .isInstanceOf(IllegalStateException.class);

        ReflectionTestUtils.setField(store, "available", true);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThatThrownBy(() -> store.recall(new float[]{0.1f}, RecallQuery.builder().build()))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findAuditMapsDecisionFactors() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<AuditEntry> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(auditRow(), 0));
                });

        var audits = store.findAudit(MemoryType.SEMANTIC, 10L);

        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).getAuditId()).isEqualTo(20L);
        assertThat(audits.get(0).getMemoryType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(audits.get(0).getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(audits.get(0).getOldValue()).isEqualTo("旧值");
        assertThat(audits.get(0).getDecisionFactors().getEvidenceCount()).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findAuditDegradesToEmpty() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(store.findAudit(MemoryType.SEMANTIC, 10L)).isEmpty();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=LongTermMemoryStoreReadTest test`

Expected: 编译失败，提示缺少 `findAudit` / `query` / `recall`。

- [x] **Step 3: 在 LongTermMemoryStore 中补读取方法**

在 `LongTermMemoryStore` 顶部补 import：

```java
import java.util.ArrayList;
```

在 `insertAudit` 方法之后补：

```java
    public List<AuditEntry> findAudit(MemoryType memoryType, long memoryId) {
        if (!isAvailable() || memoryType == null || memoryId <= 0) {
            return List.of();
        }
        var sql = """
                SELECT id, memory_type, memory_id, candidate_id, memory_key, action,
                       old_value, new_value, decision_factors, reason, actor, created_at
                FROM memory_record
                WHERE record_type='AUDIT' AND memory_type=? AND memory_id=?
                ORDER BY created_at ASC, id ASC""";
        try {
            return jdbcTemplate.query(sql, AUDIT_MAPPER, memoryType.name(), memoryId);
        } catch (DataAccessException e) {
            log.warn("长期记忆审计读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("findAudit");
            return List.of();
        }
    }

    public List<MemoryRecord> query(MemoryQuery query) {
        if (!isAvailable() || query == null || query.getType() == MemoryType.PREFERENCE) {
            return List.of();
        }
        var sql = new StringBuilder("""
                SELECT id, record_type, scope, owner_key, memory_key, task_id, conversation_id, goal,
                       value, summary, outcome, confidence, source, evidence, artifact_refs,
                       version, status, valid_from, updated_at, deleted_at, expires_at
                FROM memory_record
                WHERE record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE'""");
        var args = new ArrayList<Object>();
        if (query.getType() != null) {
            sql.append(" AND record_type=?");
            args.add(query.getType().name());
        }
        if (query.getScope() != null) {
            sql.append(" AND scope=?");
            args.add(query.getScope().name());
        }
        if (StrUtil.isNotBlank(query.getOwnerKey())) {
            sql.append(" AND owner_key=?");
            args.add(query.getOwnerKey());
        }
        if (StrUtil.isNotBlank(query.getMemoryKey())) {
            sql.append(" AND memory_key=?");
            args.add(query.getMemoryKey());
        }
        if (StrUtil.isNotBlank(query.getKeyword())) {
            sql.append(" AND (value ILIKE ? OR summary ILIKE ? OR goal ILIKE ?)");
            var like = "%" + query.getKeyword() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY updated_at DESC LIMIT ? OFFSET ?");
        args.add(Math.max(1, query.getLimit()));
        args.add(Math.max(0, query.getOffset()));
        try {
            return jdbcTemplate.query(sql.toString(), RECORD_MAPPER, args.toArray());
        } catch (DataAccessException e) {
            log.warn("长期记忆查询失败（降级为空）: {}", e.getMessage());
            degradeOnce("query");
            return List.of();
        }
    }

    public List<RecallHit> recall(float[] queryVector, RecallQuery query) {
        if (!isAvailable()) {
            throw new IllegalStateException("long-term memory unavailable");
        }
        if (query == null || queryVector == null || queryVector.length == 0) {
            return List.of();
        }
        var requested = query.getTypes();
        List<MemoryType> types;
        if (requested == null || requested.isEmpty()) {
            types = List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC);
        } else {
            types = requested.stream()
                    .filter(type -> type == MemoryType.SEMANTIC || type == MemoryType.EPISODIC)
                    .distinct()
                    .toList();
        }
        if (types.isEmpty()) {
            return List.of();
        }
        var sql = new StringBuilder("""
                SELECT id, record_type, memory_key, COALESCE(value, summary) AS hit_value,
                       1 - (embedding <=> ?::vector) AS score, confidence, source, updated_at, evidence
                FROM memory_record
                WHERE record_type IN (""");
        var args = new ArrayList<Object>();
        args.add(VectorLiterals.toVectorLiteral(queryVector));
        for (int i = 0; i < types.size(); i++) {
            if (i > 0) {
                sql.append(',');
            }
            sql.append('?');
            args.add(types.get(i).name());
        }
        sql.append("""
                ) AND status='ACTIVE' AND embedding IS NOT NULL
                  AND 1 - (embedding <=> ?::vector) >= ?""");
        args.add(VectorLiterals.toVectorLiteral(queryVector));
        args.add(query.getMinScore());
        if (StrUtil.isNotBlank(query.getConversationId())) {
            sql.append(" AND (scope='GLOBAL' OR (scope='CONVERSATION' AND owner_key=?))");
            args.add(query.getConversationId());
        } else {
            sql.append(" AND scope='GLOBAL'");
        }
        sql.append(" ORDER BY embedding <=> ?::vector LIMIT ?");
        args.add(VectorLiterals.toVectorLiteral(queryVector));
        args.add(Math.max(1, query.getTopK()));
        return jdbcTemplate.query(sql.toString(), HIT_MAPPER, args.toArray());
    }

    private static final RowMapper<AuditEntry> AUDIT_MAPPER = LongTermMemoryStore::mapAudit;

    private static final RowMapper<RecallHit> HIT_MAPPER = (rs, rowNum) -> RecallHit.builder()
            .type(enumOf(MemoryType.class, rs.getString("record_type")))
            .id(rs.getLong("id"))
            .memoryKey(rs.getString("memory_key"))
            .value(rs.getString("hit_value"))
            .score(rs.getDouble("score"))
            .confidence(rs.getDouble("confidence"))
            .source(enumOf(MemorySource.class, rs.getString("source")))
            .updatedAt(epoch(rs.getTimestamp("updated_at")))
            .evidence(readEvidence(rs.getString("evidence")))
            .build();

    private static AuditEntry mapAudit(ResultSet rs, int rowNum) throws SQLException {
        return AuditEntry.builder()
                .auditId(rs.getLong("id"))
                .memoryType(enumOf(MemoryType.class, rs.getString("memory_type")))
                .memoryId(nullableLong(rs, "memory_id"))
                .candidateId(rs.getString("candidate_id"))
                .memoryKey(rs.getString("memory_key"))
                .action(enumOf(AuditAction.class, rs.getString("action")))
                .oldValue(rs.getString("old_value"))
                .newValue(rs.getString("new_value"))
                .decisionFactors(readDecisionFactors(rs.getString("decision_factors")))
                .reason(rs.getString("reason"))
                .actor(rs.getString("actor"))
                .createdAt(epoch(rs.getTimestamp("created_at")))
                .build();
    }

    private static AuditEntry.DecisionFactors readDecisionFactors(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, AuditEntry.DecisionFactors.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        var value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=LongTermMemoryStoreReadTest test`

Expected: PASS（9 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreReadTest.java
git commit -m "feat(memory): 实现长期记忆查询、召回与审计读取"
```

---

## Task 5: 冲突裁决、审计构造与嵌入端口

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/SemanticConflictResolver.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/AuditEntries.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/MemoryEmbeddingPort.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultMemoryEmbeddingPort.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/SemanticConflictResolverTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/AuditEntriesTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultMemoryEmbeddingPortTest.java`

**Interfaces:**
- Produces:
  - `SemanticConflictResolver.resolve(MemoryRecord current, MemoryCandidate candidate): Resolution`
  - `Resolution { boolean candidateWins, String reason }`
  - `AuditEntries.fromCandidate(...)` / `fromRecord(...)` / `fromPreference(...)` / `fromPreferenceRecord(...)`
  - `MemoryEmbeddingPort.embed(String text): float[]`
  - `DefaultMemoryEmbeddingPort(EmbeddingService)`
- Consumes: `MemoryRecord`、`MemoryCandidate`、`UserPreference`、`AuditEntry`、`EmbeddingService`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/SemanticConflictResolverTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.MemorySource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticConflictResolverTest {

    private static MemoryRecord current(MemorySource source, double confidence, long validFrom) {
        return MemoryRecord.builder()
                .id(10L)
                .source(source)
                .confidence(confidence)
                .validFrom(validFrom)
                .value("当前值")
                .build();
    }

    private static MemoryCandidate candidate(MemorySource source, double confidence, long observedAt) {
        return MemoryCandidate.builder()
                .source(source)
                .confidence(confidence)
                .observedAt(observedAt)
                .value("候选值")
                .build();
    }

    @Test
    void higherSourceRankWins() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.REPORT_ARTIFACT, 0.99, 9_999L),
                candidate(MemorySource.VERIFIED_TOOL, 0.5, 1L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).contains("来源可信度更高");
    }

    @Test
    void lowerSourceRankLoses() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.5, 1L),
                candidate(MemorySource.REPORT_ARTIFACT, 0.99, 9_999L));

        assertThat(result.candidateWins()).isFalse();
        assertThat(result.reason()).contains("来源可信度低于当前值");
    }

    @Test
    void sameSourceHigherConfidenceWins() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.6, 9_999L),
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 1L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).contains("置信度更高");
    }

    @Test
    void sameSourceSameConfidenceNewerObservationWins() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.9, 100L),
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 200L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).contains("观察时间更新");
    }

    @Test
    void fullTieKeepsCurrent() {
        var result = SemanticConflictResolver.resolve(
                current(MemorySource.VERIFIED_TOOL, 0.9, 100L),
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 100L));

        assertThat(result.candidateWins()).isFalse();
        assertThat(result.reason()).contains("保留当前值");
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/AuditEntriesTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuditEntriesTest {

    private static EvidenceRef evidence() {
        return EvidenceRef.builder().kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build();
    }

    @Test
    void fromCandidateCarriesDecisionFactors() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .memoryKey("market.size")
                .source(MemorySource.VERIFIED_TOOL)
                .confidence(0.9)
                .observedAt(100L)
                .evidence(List.of(evidence()))
                .build();

        var audit = AuditEntries.fromCandidate(candidate, AuditAction.INSERT, null,
                null, "增长 30%", "准入通过", "system");

        assertThat(audit.getMemoryType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(audit.getCandidateId()).isEqualTo("cand-1");
        assertThat(audit.getMemoryKey()).isEqualTo("market.size");
        assertThat(audit.getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(audit.getNewValue()).isEqualTo("增长 30%");
        assertThat(audit.getDecisionFactors().getSourceCredibility()).isEqualTo(4.0);
        assertThat(audit.getDecisionFactors().getConfidence()).isEqualTo(0.9);
        assertThat(audit.getDecisionFactors().getObservedAt()).isEqualTo(100L);
        assertThat(audit.getDecisionFactors().getEvidenceCount()).isEqualTo(1);
    }

    @Test
    void fromRecordAndPreferenceRecordUseStoredValues() {
        var record = MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.EPISODIC)
                .memoryKey(null)
                .value(null)
                .summary("报告正文")
                .source(MemorySource.REPORT_ARTIFACT)
                .confidence(1.0)
                .validFrom(100L)
                .evidence(List.of(evidence()))
                .build();

        var recordAudit = AuditEntries.fromRecord(record, AuditAction.DELETE, "删除", "admin");
        assertThat(recordAudit.getMemoryType()).isEqualTo(MemoryType.EPISODIC);
        assertThat(recordAudit.getMemoryId()).isEqualTo(10L);
        assertThat(recordAudit.getOldValue()).isEqualTo("报告正文");
        assertThat(recordAudit.getActor()).isEqualTo("admin");

        var preference = UserPreference.builder()
                .id(20L)
                .prefKey("report.language")
                .prefValue("中文")
                .source(MemorySource.USER_EXPLICIT)
                .confidence(0.95)
                .validFrom(200L)
                .evidence(List.of(evidence()))
                .build();
        var preferenceAudit = AuditEntries.fromPreferenceRecord(preference, AuditAction.PURGE, "物理删除", "admin");
        assertThat(preferenceAudit.getMemoryType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(preferenceAudit.getMemoryKey()).isEqualTo("report.language");
        assertThat(preferenceAudit.getOldValue()).isEqualTo("中文");
        assertThat(preferenceAudit.getAction()).isEqualTo(AuditAction.PURGE);
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultMemoryEmbeddingPortTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DefaultMemoryEmbeddingPortTest {

    @Test
    void delegatesToEmbeddingService() {
        var embeddingService = mock(EmbeddingService.class);
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f, 0.2f}));
        var port = new DefaultMemoryEmbeddingPort(embeddingService);

        assertThat(port.embed("文本")).containsExactly(0.1f, 0.2f);
    }

    @Test
    void emptyResultIsFailure() {
        var embeddingService = mock(EmbeddingService.class);
        when(embeddingService.embed(anyList())).thenReturn(List.of());
        var port = new DefaultMemoryEmbeddingPort(embeddingService);

        assertThatThrownBy(() -> port.embed("文本")).isInstanceOf(IllegalStateException.class);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=SemanticConflictResolverTest,AuditEntriesTest,DefaultMemoryEmbeddingPortTest test`

Expected: 编译失败，提示缺少对应类。

- [x] **Step 3: 写冲突裁决器与审计构造器**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/SemanticConflictResolver.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.MemoryRecord;
import com.xtfcg.orchestraresearch.memory.api.MemorySource;

/**
 * 语义记忆冲突裁决：来源可信度 → 置信度 → 观察时间 → 保留当前值；纯函数，不调用 LLM。
 */
public final class SemanticConflictResolver {

    private SemanticConflictResolver() {
    }

    public static Resolution resolve(MemoryRecord current, MemoryCandidate candidate) {
        if (current == null) {
            return new Resolution(true, "无当前值");
        }
        var candidateRank = rank(candidate.getSource());
        var currentRank = rank(current.getSource());
        if (candidateRank != currentRank) {
            return candidateRank > currentRank
                    ? new Resolution(true, "来源可信度更高")
                    : new Resolution(false, "来源可信度低于当前值");
        }
        var byConfidence = Double.compare(candidate.getConfidence(), current.getConfidence());
        if (byConfidence != 0) {
            return byConfidence > 0
                    ? new Resolution(true, "置信度更高")
                    : new Resolution(false, "置信度低于当前值");
        }
        if (candidate.getObservedAt() != current.getValidFrom()) {
            return candidate.getObservedAt() > current.getValidFrom()
                    ? new Resolution(true, "观察时间更新")
                    : new Resolution(false, "观察时间早于当前值");
        }
        return new Resolution(false, "来源、置信度、观察时间均不占优，保留当前值");
    }

    private static int rank(MemorySource source) {
        return source == null ? 0 : source.rank();
    }

    public record Resolution(boolean candidateWins, String reason) {
    }
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/AuditEntries.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;

/**
 * 审计条目构造：统一补齐裁决因子，保证长期记忆与偏好的审计形状一致。
 */
public final class AuditEntries {

    private AuditEntries() {
    }

    public static AuditEntry fromCandidate(MemoryCandidate candidate, AuditAction action, Long memoryId,
                                           String oldValue, String newValue, String reason, String actor) {
        return AuditEntry.builder()
                .memoryType(candidate.getType())
                .memoryId(memoryId)
                .candidateId(candidate.getCandidateId())
                .memoryKey(candidate.getMemoryKey())
                .action(action)
                .oldValue(oldValue)
                .newValue(newValue)
                .decisionFactors(factors(candidate.getSource(), candidate.getConfidence(),
                        candidate.getObservedAt(), size(candidate.getEvidence())))
                .reason(reason)
                .actor(actor)
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromRecord(MemoryRecord record, AuditAction action, String reason, String actor) {
        var memoryType = record.getRecordType() == MemoryRecordType.EPISODIC
                ? MemoryType.EPISODIC : MemoryType.SEMANTIC;
        return AuditEntry.builder()
                .memoryType(memoryType)
                .memoryId(record.getId())
                .memoryKey(record.getMemoryKey())
                .action(action)
                .oldValue(content(record))
                .decisionFactors(factors(record.getSource(), record.getConfidence(),
                        record.getValidFrom(), size(record.getEvidence())))
                .reason(reason)
                .actor(actor)
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromPreference(MemoryCandidate candidate, Long memoryId, AuditAction action,
                                            String oldValue, String newValue, String reason) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(memoryId)
                .candidateId(candidate.getCandidateId())
                .memoryKey(candidate.getMemoryKey())
                .action(action)
                .oldValue(oldValue)
                .newValue(newValue)
                .decisionFactors(factors(candidate.getSource(), candidate.getConfidence(),
                        candidate.getObservedAt(), size(candidate.getEvidence())))
                .reason(reason)
                .actor("system")
                .createdAt(System.currentTimeMillis())
                .build();
    }

    public static AuditEntry fromPreferenceRecord(UserPreference preference, AuditAction action,
                                                  String reason, String actor) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(preference.getId())
                .memoryKey(preference.getPrefKey())
                .action(action)
                .oldValue(preference.getPrefValue())
                .decisionFactors(factors(preference.getSource(), preference.getConfidence(),
                        preference.getValidFrom(), size(preference.getEvidence())))
                .reason(reason)
                .actor(actor)
                .createdAt(System.currentTimeMillis())
                .build();
    }

    private static AuditEntry.DecisionFactors factors(MemorySource source, double confidence,
                                                      long observedAt, int evidenceCount) {
        return AuditEntry.DecisionFactors.builder()
                .sourceCredibility(source == null ? 0 : source.rank())
                .confidence(confidence)
                .observedAt(observedAt)
                .evidenceCount(evidenceCount)
                .build();
    }

    private static int size(List<EvidenceRef> evidence) {
        return evidence == null ? 0 : evidence.size();
    }

    private static String content(MemoryRecord record) {
        return record.getValue() == null ? record.getSummary() : record.getValue();
    }
}
```

- [x] **Step 4: 写嵌入端口与默认实现**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/MemoryEmbeddingPort.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

/** 长期记忆嵌入端口：测试可替换，生产默认委托 EmbeddingService。 */
public interface MemoryEmbeddingPort {

    float[] embed(String text);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultMemoryEmbeddingPort.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import org.springframework.stereotype.Component;

import java.util.List;

/** 默认嵌入端口：复用知识库的 EmbeddingService（同一模型与维度）。 */
@Component
public class DefaultMemoryEmbeddingPort implements MemoryEmbeddingPort {

    private final EmbeddingService embeddingService;

    public DefaultMemoryEmbeddingPort(EmbeddingService embeddingService) {
        this.embeddingService = embeddingService;
    }

    @Override
    public float[] embed(String text) {
        var vectors = embeddingService.embed(List.of(text));
        if (vectors == null || vectors.isEmpty()) {
            throw new IllegalStateException("embedding returned empty");
        }
        return vectors.get(0);
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=SemanticConflictResolverTest,AuditEntriesTest,DefaultMemoryEmbeddingPortTest test`

Expected: PASS（9 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/longterm/SemanticConflictResolver.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/AuditEntries.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/MemoryEmbeddingPort.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultMemoryEmbeddingPort.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/SemanticConflictResolverTest.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/AuditEntriesTest.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultMemoryEmbeddingPortTest.java
git commit -m "feat(memory): 新增冲突裁决、审计构造与嵌入端口"
```

---

## Task 6: LongTermMemoryService 写路径（apply + auditRejection）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMemoryService.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceWriteTest.java`

**Interfaces:**
- Produces:
  - `LongTermMemoryService`（完整接口，读/删方法在本任务先返回空实现，Task 7/8 替换）
  - `DefaultLongTermMemoryService(LongTermMemoryStore, MemoryEmbeddingPort, LongTermMemoryProperties)`
- Consumes: Task 1-5 全部产物。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceWriteTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultLongTermMemoryServiceWriteTest {

    private LongTermMemoryStore store;
    private MemoryEmbeddingPort embeddingPort;
    private LongTermMemoryProperties props;
    private DefaultLongTermMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        embeddingPort = mock(MemoryEmbeddingPort.class);
        props = new LongTermMemoryProperties();
        service = new DefaultLongTermMemoryService(store, embeddingPort, props);
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.TOOL_RESULT).ref("s1").observedAt(1L).build();
    }

    private static MemoryCandidate candidate(MemoryType type) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(type)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey(type == MemoryType.EPISODIC ? null : "market.size")
                .value(type == MemoryType.EPISODIC ? null : "增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(type == MemoryType.EPISODIC
                        ? MemorySource.REPORT_ARTIFACT : MemorySource.VERIFIED_TOOL)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(2000L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static MemoryRecord current(MemorySource source, double confidence, long validFrom) {
        return MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("旧值")
                .confidence(confidence)
                .source(source)
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(validFrom)
                .updatedAt(validFrom)
                .build();
    }

    private static AdmissionDecision accepted() {
        return AdmissionDecision.builder()
                .candidateId("cand-1").accepted(true)
                .outcome(AdmissionOutcome.ACCEPT).reason("全部规则通过").decidedAt(1L).build();
    }

    private static AdmissionDecision rejected() {
        return AdmissionDecision.builder()
                .candidateId("cand-1").accepted(false)
                .outcome(AdmissionOutcome.REJECT).reason("来源不可信").decidedAt(1L).build();
    }

    @Test
    void disabledOrRejectedOrPreferenceIsPolicyRejected() {
        props.setEnabled(false);
        assertThat(service.apply(candidate(MemoryType.SEMANTIC), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.REJECTED_POLICY);
        props.setEnabled(true);
        assertThat(service.apply(candidate(MemoryType.SEMANTIC), rejected()).getOutcome())
                .isEqualTo(WriteOutcome.REJECTED_POLICY);
        assertThat(service.apply(candidate(MemoryType.PREFERENCE), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.REJECTED_POLICY);
        verifyNoInteractions(store, embeddingPort);
    }

    @Test
    void semanticInsertWritesRecordAndInsertAudit() {
        when(store.findActiveSemantic(any(), anyString(), anyString())).thenReturn(Optional.empty());
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f, 0.2f});
        when(store.insertRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            MemoryRecord record = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(2);
            record.setId(10L);
            audit.setMemoryId(10L);
            audit.setAuditId(20L);
            return record;
        });

        var result = service.apply(candidate(MemoryType.SEMANTIC), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        assertThat(result.getMemoryId()).isEqualTo(10L);
        assertThat(result.getVersion()).isEqualTo(1);
        assertThat(result.getAuditId()).isEqualTo(20L);

        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertRecordWithAudit(any(), any(), auditCaptor.capture());
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("增长 30%");
        assertThat(auditCaptor.getValue().getMemoryType()).isEqualTo(MemoryType.SEMANTIC);
    }

    @Test
    void semanticConflictWinnerUpdatesWithAudit() {
        when(store.findActiveSemantic(any(), anyString(), anyString()))
                .thenReturn(Optional.of(current(MemorySource.VERIFIED_TOOL, 0.9, 100L)));
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f});
        when(store.updateRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(21L);
            return true;
        });

        var result = service.apply(candidate(MemoryType.SEMANTIC), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        assertThat(result.getMemoryId()).isEqualTo(10L);
        assertThat(result.getVersion()).isEqualTo(2);
        assertThat(result.getAuditId()).isEqualTo(21L);
        verify(store, never()).insertRecordWithAudit(any(), any(), any());
    }

    @Test
    void semanticConflictLoserWritesRejectAudit() {
        when(store.findActiveSemantic(any(), anyString(), anyString()))
                .thenReturn(Optional.of(current(MemorySource.USER_EXPLICIT, 0.9, 100L)));
        when(store.insertAudit(any())).thenReturn(30L);

        var result = service.apply(candidate(MemoryType.SEMANTIC), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.REJECTED_CONFLICT);
        assertThat(result.getMemoryId()).isEqualTo(10L);
        assertThat(result.getAuditId()).isEqualTo(30L);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertAudit(auditCaptor.capture());
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(auditCaptor.getValue().getOldValue()).isEqualTo("旧值");
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("增长 30%");
        verify(store, never()).insertRecordWithAudit(any(), any(), any());
        verify(store, never()).updateRecordWithAudit(any(), any(), any());
    }

    @Test
    void episodicInsertAndDuplicate() {
        when(store.findEpisodicByTaskId("task-1")).thenReturn(Optional.empty());
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f});
        when(store.insertRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            MemoryRecord record = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(2);
            record.setId(11L);
            audit.setAuditId(31L);
            return record;
        });

        var inserted = service.apply(candidate(MemoryType.EPISODIC), accepted());
        assertThat(inserted.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        assertThat(inserted.getMemoryId()).isEqualTo(11L);

        when(store.findEpisodicByTaskId("task-1")).thenReturn(Optional.of(
                MemoryRecord.builder().id(11L).version(1).status(MemoryStatus.ACTIVE).build()));
        var duplicate = service.apply(candidate(MemoryType.EPISODIC), accepted());
        assertThat(duplicate.getOutcome()).isEqualTo(WriteOutcome.DUPLICATE);
        assertThat(duplicate.getMemoryId()).isEqualTo(11L);
        verify(store, times(1)).insertRecordWithAudit(any(), any(), any());
    }

    @Test
    void embeddingEmptyOrStoreFailureReturnsFailed() {
        when(store.findActiveSemantic(any(), anyString(), anyString())).thenReturn(Optional.empty());
        when(embeddingPort.embed(anyString())).thenReturn(new float[0]);

        assertThat(service.apply(candidate(MemoryType.SEMANTIC), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.FAILED);

        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f});
        when(store.insertRecordWithAudit(any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThat(service.apply(candidate(MemoryType.SEMANTIC), accepted()).getOutcome())
                .isEqualTo(WriteOutcome.FAILED);
    }

    @Test
    void auditRejectionWritesRejectAudit() {
        when(store.insertAudit(any())).thenReturn(40L);

        var auditId = service.auditRejection(candidate(MemoryType.SEMANTIC), rejected());

        assertThat(auditId).isEqualTo(40L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertAudit(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(captor.getValue().getCandidateId()).isEqualTo("cand-1");
        assertThat(captor.getValue().getMemoryId()).isNull();
        assertThat(captor.getValue().getReason()).isEqualTo("来源不可信");
    }

    @Test
    void auditRejectionSkipsAcceptedCandidates() {
        assertThat(service.auditRejection(candidate(MemoryType.SEMANTIC), accepted())).isNull();
        verifyNoInteractions(store);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultLongTermMemoryServiceWriteTest test`

Expected: 编译失败，提示缺少 `LongTermMemoryService` / `DefaultLongTermMemoryService`。

- [x] **Step 3: 写接口与默认实现（写路径）**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMemoryService.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;
import java.util.Optional;

/** 长期语义/情景记忆服务：只处理 SEMANTIC/EPISODIC；偏好在 PreferenceService。 */
public interface LongTermMemoryService {

    RecallResult recall(RecallQuery query);

    WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision);

    Optional<MemoryRecord> get(MemoryType type, long id);

    List<MemoryRecord> query(MemoryQuery query);

    List<AuditEntry> audit(MemoryType type, long id);

    DeleteResult delete(MemoryType type, long id, String actor, String reason, boolean purge);

    Long auditRejection(MemoryCandidate candidate, AdmissionDecision decision);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryService.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 长期记忆默认实现：只接收已准入候选；语义冲突按纯规则裁决；写入与审计由 Store 事务保证。
 */
@Slf4j
@Service
public class DefaultLongTermMemoryService implements LongTermMemoryService {

    private final LongTermMemoryStore store;
    private final MemoryEmbeddingPort embeddingPort;
    private final LongTermMemoryProperties props;

    public DefaultLongTermMemoryService(LongTermMemoryStore store,
                                        MemoryEmbeddingPort embeddingPort,
                                        LongTermMemoryProperties props) {
        this.store = store;
        this.embeddingPort = embeddingPort;
        this.props = props;
    }

    @Override
    public WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision) {
        if (!props.isEnabled()) {
            return policy("长期记忆未启用");
        }
        if (candidate == null || decision == null || !decision.isAccepted()) {
            return policy("未准入候选不得写入");
        }
        if (candidate.getType() == null) {
            return policy("记忆类型为空");
        }
        if (candidate.getType() == MemoryType.PREFERENCE) {
            return policy("偏好候选请使用 PreferenceService");
        }
        if (candidate.getScope() == null) {
            return policy("记忆作用域为空");
        }
        if (candidate.getScope() == MemoryScope.PROJECT) {
            return policy("PROJECT 作用域暂未支持");
        }
        try {
            return switch (candidate.getType()) {
                case SEMANTIC -> applySemantic(candidate);
                case EPISODIC -> applyEpisodic(candidate);
                case PREFERENCE -> policy("偏好候选请使用 PreferenceService");
            };
        } catch (DuplicateKeyException e) {
            auditRejection(candidate, rejected("并发写入冲突，已有同键记录"));
            return WriteResult.builder()
                    .outcome(WriteOutcome.REJECTED_CONFLICT)
                    .reason("并发写入冲突，已有同键记录")
                    .build();
        } catch (RuntimeException e) {
            log.warn("长期记忆写入失败（不影响主任务）: {}", e.getMessage());
            return failed("写入失败: " + e.getMessage());
        }
    }

    @Override
    public Long auditRejection(MemoryCandidate candidate, AdmissionDecision decision) {
        if (candidate == null || decision == null || decision.isAccepted()) {
            return null;
        }
        try {
            var audit = AuditEntries.fromCandidate(candidate, AuditAction.REJECT, null, null,
                    StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()),
                    StrUtil.blankToDefault(decision.getReason(), "准入拒绝"), "admission");
            return store.insertAudit(audit);
        } catch (RuntimeException e) {
            log.warn("拒绝候选审计写入失败（不影响主任务）: {}", e.getMessage());
            return null;
        }
    }

    private WriteResult applySemantic(MemoryCandidate candidate) {
        var ownerKey = resolveOwnerKey(candidate);
        if (StrUtil.isBlank(candidate.getMemoryKey()) || StrUtil.isBlank(ownerKey)) {
            return policy("语义候选缺少 memoryKey 或 ownerKey");
        }
        var current = store.findActiveSemantic(candidate.getScope(), ownerKey, candidate.getMemoryKey());
        if (current.isPresent()) {
            var resolution = SemanticConflictResolver.resolve(current.get(), candidate);
            if (!resolution.candidateWins()) {
                var audit = AuditEntries.fromCandidate(candidate, AuditAction.REJECT,
                        current.get().getId(), current.get().getValue(), candidate.getValue(),
                        resolution.reason(), "conflict");
                var auditId = store.insertAudit(audit);
                return WriteResult.builder()
                        .outcome(WriteOutcome.REJECTED_CONFLICT)
                        .memoryId(current.get().getId())
                        .version(current.get().getVersion())
                        .auditId(auditId)
                        .reason(resolution.reason())
                        .build();
            }
            var record = toSemanticRecord(candidate, current.get());
            var embedding = embed(record.getValue());
            var audit = AuditEntries.fromCandidate(candidate, AuditAction.UPDATE, record.getId(),
                    current.get().getValue(), record.getValue(),
                    "冲突裁决：新值胜出（" + resolution.reason() + "）", "system");
            var updated = store.updateRecordWithAudit(record, embedding, audit);
            return updated ? updated(record, audit) : failed("更新未生效");
        }
        var record = toSemanticRecord(candidate, null);
        var embedding = embed(record.getValue());
        var audit = AuditEntries.fromCandidate(candidate, AuditAction.INSERT, null, null,
                record.getValue(), "准入通过", "system");
        var inserted = store.insertRecordWithAudit(record, embedding, audit);
        return inserted(inserted, audit);
    }

    private WriteResult applyEpisodic(MemoryCandidate candidate) {
        if (StrUtil.isBlank(candidate.getOriginTaskId())) {
            return policy("情景候选缺少 originTaskId");
        }
        var existing = store.findEpisodicByTaskId(candidate.getOriginTaskId());
        if (existing.isPresent()) {
            return WriteResult.builder()
                    .outcome(WriteOutcome.DUPLICATE)
                    .memoryId(existing.get().getId())
                    .version(existing.get().getVersion())
                    .reason("同一任务已存在情景记忆")
                    .build();
        }
        var record = toEpisodicRecord(candidate);
        var embedding = embed(record.getSummary());
        var audit = AuditEntries.fromCandidate(candidate, AuditAction.INSERT, null, null,
                record.getSummary(), "准入通过", "system");
        var inserted = store.insertRecordWithAudit(record, embedding, audit);
        return inserted(inserted, audit);
    }

    private MemoryRecord toSemanticRecord(MemoryCandidate candidate, MemoryRecord current) {
        var now = System.currentTimeMillis();
        var observedAt = candidate.getObservedAt() > 0 ? candidate.getObservedAt() : now;
        return MemoryRecord.builder()
                .id(current == null ? null : current.getId())
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(candidate.getScope())
                .ownerKey(resolveOwnerKey(candidate))
                .memoryKey(candidate.getMemoryKey())
                .taskId(candidate.getOriginTaskId())
                .conversationId(candidate.getOriginConversationId())
                .goal(current == null ? null : current.getGoal())
                .value(StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()))
                .summary(truncate(candidate.getSummary(), props.getMaxSummaryChars()))
                .confidence(candidate.getConfidence())
                .source(candidate.getSource())
                .evidence(new ArrayList<>(safe(candidate.getEvidence())))
                .artifactRefs(current == null ? new ArrayList<>() : current.getArtifactRefs())
                .version(current == null ? 1 : current.getVersion() + 1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(observedAt)
                .updatedAt(now)
                .expiresAt(current == null ? null : current.getExpiresAt())
                .build();
    }

    private MemoryRecord toEpisodicRecord(MemoryCandidate candidate) {
        var now = System.currentTimeMillis();
        var observedAt = candidate.getObservedAt() > 0 ? candidate.getObservedAt() : now;
        return MemoryRecord.builder()
                .recordType(MemoryRecordType.EPISODIC)
                .scope(candidate.getScope())
                .ownerKey(resolveOwnerKey(candidate))
                .taskId(candidate.getOriginTaskId())
                .conversationId(candidate.getOriginConversationId())
                .goal(candidate.getMemoryKey())
                .value(candidate.getValue())
                .summary(truncate(StrUtil.blankToDefault(candidate.getSummary(), candidate.getValue()),
                        props.getMaxSummaryChars()))
                .outcome(TaskStatus.SUCCEEDED)
                .confidence(candidate.getConfidence())
                .source(candidate.getSource())
                .evidence(new ArrayList<>(safe(candidate.getEvidence())))
                .artifactRefs(artifactRefs(candidate.getEvidence()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(observedAt)
                .updatedAt(now)
                .build();
    }

    private String resolveOwnerKey(MemoryCandidate candidate) {
        return switch (candidate.getScope()) {
            case GLOBAL -> "global";
            case CONVERSATION -> StrUtil.blankToDefault(
                    candidate.getOriginConversationId(), candidate.getOwnerKey());
            case PROJECT -> candidate.getOwnerKey();
        };
    }

    private float[] embed(String text) {
        var vector = embeddingPort.embed(StrUtil.nullToEmpty(text));
        if (vector == null || vector.length == 0) {
            throw new IllegalStateException("embedding empty");
        }
        return vector;
    }

    private static List<String> artifactRefs(List<EvidenceRef> evidence) {
        if (evidence == null) {
            return new ArrayList<>();
        }
        return evidence.stream()
                .filter(ref -> ref != null
                        && (ref.getKind() == EvidenceKind.ARTIFACT || ref.getKind() == EvidenceKind.REPORT)
                        && StrUtil.isNotBlank(ref.getRef()))
                .map(EvidenceRef::getRef)
                .distinct()
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    private static WriteResult inserted(MemoryRecord record, AuditEntry audit) {
        return WriteResult.builder()
                .outcome(WriteOutcome.INSERTED)
                .memoryId(record.getId())
                .version(record.getVersion())
                .auditId(audit.getAuditId())
                .reason("写入成功")
                .build();
    }

    private static WriteResult updated(MemoryRecord record, AuditEntry audit) {
        return WriteResult.builder()
                .outcome(WriteOutcome.UPDATED)
                .memoryId(record.getId())
                .version(record.getVersion())
                .auditId(audit.getAuditId())
                .reason("更新成功")
                .build();
    }

    private static WriteResult policy(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.REJECTED_POLICY).reason(reason).build();
    }

    private static WriteResult failed(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.FAILED).reason(reason).build();
    }

    private static AdmissionDecision rejected(String reason) {
        return AdmissionDecision.builder()
                .accepted(false).outcome(AdmissionOutcome.REJECT).reason(reason)
                .decidedAt(System.currentTimeMillis()).build();
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || maxChars <= 0 || text.length() <= maxChars) {
            return text;
        }
        if (maxChars <= 1) {
            return text.substring(0, maxChars);
        }
        return text.substring(0, maxChars - 1) + "…";
    }

    // ===== 读/删方法在 Task 7/8 替换；本任务先保留空实现保证编译 =====

    @Override
    public RecallResult recall(RecallQuery query) {
        return RecallResult.builder().build();
    }

    @Override
    public Optional<MemoryRecord> get(MemoryType type, long id) {
        return Optional.empty();
    }

    @Override
    public List<MemoryRecord> query(MemoryQuery query) {
        return List.of();
    }

    @Override
    public List<AuditEntry> audit(MemoryType type, long id) {
        return List.of();
    }

    @Override
    public DeleteResult delete(MemoryType type, long id, String actor, String reason, boolean purge) {
        return DeleteResult.builder().outcome(DeleteOutcome.NOT_FOUND).reason("not implemented").build();
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=DefaultLongTermMemoryServiceWriteTest test`

Expected: PASS（8 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMemoryService.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryService.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceWriteTest.java
git commit -m "feat(memory): 实现长期记忆写入与拒绝审计"
```

---

## Task 7: 长期记忆召回（排序 + 预算裁剪 + 降级）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/RecallRanker.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/RecallBudgetTrimmer.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/RecallRankerTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/RecallBudgetTrimmerTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceRecallTest.java`

**Interfaces:**
- Produces:
  - `RecallRanker.rank(List<RecallHit>, int limit): List<RecallHit>`
  - `RecallBudgetTrimmer.trim(List<RecallHit>, int maxChars): TrimResult`；`TrimResult.hits()` / `omitted()`
  - `DefaultLongTermMemoryService.recall(RecallQuery)` 完整实现
- Consumes: `MemoryEmbeddingPort`、`LongTermMemoryStore.recall`、`LongTermMemoryProperties`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/RecallRankerTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.RecallHit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecallRankerTest {

    private static RecallHit hit(long id, double score, double confidence, long updatedAt) {
        return RecallHit.builder()
                .id(id).score(score).confidence(confidence).updatedAt(updatedAt)
                .value("v" + id).build();
    }

    @Test
    void sortsByScoreThenConfidenceThenUpdatedAtThenId() {
        var ranked = RecallRanker.rank(List.of(
                hit(1, 0.8, 0.5, 10),
                hit(2, 0.9, 0.5, 10),
                hit(3, 0.8, 0.9, 10),
                hit(4, 0.8, 0.5, 20),
                hit(5, 0.8, 0.5, 10)), 10);

        assertThat(ranked).extracting(RecallHit::getId)
                .containsExactly(2L, 3L, 4L, 5L, 1L);
    }

    @Test
    void limitCutsFromTheEnd() {
        var ranked = RecallRanker.rank(List.of(
                hit(1, 0.9, 0.9, 10),
                hit(2, 0.8, 0.9, 10),
                hit(3, 0.7, 0.9, 10)), 2);

        assertThat(ranked).extracting(RecallHit::getId).containsExactly(1L, 2L);
    }

    @Test
    void emptyInputReturnsEmpty() {
        assertThat(RecallRanker.rank(null, 5)).isEmpty();
        assertThat(RecallRanker.rank(List.of(), 5)).isEmpty();
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/RecallBudgetTrimmerTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.RecallHit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecallBudgetTrimmerTest {

    private static RecallHit hit(long id, String value) {
        return RecallHit.builder().id(id).value(value).build();
    }

    @Test
    void keepsAllWhenWithinBudget() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc"), hit(2, "def")), 10);

        assertThat(result.hits()).hasSize(2);
        assertThat(result.omitted()).isFalse();
    }

    @Test
    void truncatesLastAndMarksOmitted() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc"), hit(2, "defgh")), 5);

        assertThat(result.hits()).hasSize(2);
        assertThat(result.hits().get(0).getValue()).isEqualTo("abc");
        assertThat(result.hits().get(1).getValue()).isEqualTo("de");
        assertThat(result.omitted()).isTrue();
    }

    @Test
    void budgetExhaustedDropsRemainingHits() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc"), hit(2, "def")), 3);

        assertThat(result.hits()).extracting(RecallHit::getId).containsExactly(1L);
        assertThat(result.omitted()).isTrue();
    }

    @Test
    void nonPositiveBudgetIsTreatedAsOneChar() {
        var result = RecallBudgetTrimmer.trim(List.of(hit(1, "abc")), 0);

        assertThat(result.hits()).hasSize(1);
        assertThat(result.hits().get(0).getValue()).isEqualTo("a");
        assertThat(result.omitted()).isTrue();
    }

    @Test
    void emptyInputReturnsEmpty() {
        var result = RecallBudgetTrimmer.trim(List.of(), 10);

        assertThat(result.hits()).isEmpty();
        assertThat(result.omitted()).isFalse();
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceRecallTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultLongTermMemoryServiceRecallTest {

    private LongTermMemoryStore store;
    private MemoryEmbeddingPort embeddingPort;
    private LongTermMemoryProperties props;
    private DefaultLongTermMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        embeddingPort = mock(MemoryEmbeddingPort.class);
        props = new LongTermMemoryProperties();
        service = new DefaultLongTermMemoryService(store, embeddingPort, props);
        when(store.isAvailable()).thenReturn(true);
    }

    private static RecallHit hit(long id, double score, double confidence, long updatedAt, String value) {
        return RecallHit.builder()
                .type(MemoryType.SEMANTIC).id(id).memoryKey("k" + id)
                .value(value).score(score).confidence(confidence)
                .source(MemorySource.VERIFIED_TOOL).updatedAt(updatedAt)
                .build();
    }

    @Test
    void blankQueryOrDisabledReturnsEmptyWithoutEmbedding() {
        assertThat(service.recall(RecallQuery.builder().query(" ").build()).getHits()).isEmpty();
        props.setEnabled(false);
        assertThat(service.recall(RecallQuery.builder().query("任务").build()).getHits()).isEmpty();
        verifyNoInteractions(embeddingPort);
        verify(store, never()).recall(any(), any());
    }

    @Test
    void preferenceOnlyTypesReturnEmptyWithoutEmbedding() {
        var result = service.recall(RecallQuery.builder()
                .query("任务").types(List.of(MemoryType.PREFERENCE)).build());

        assertThat(result.getHits()).isEmpty();
        assertThat(result.isDegraded()).isFalse();
        verifyNoInteractions(embeddingPort);
    }

    @Test
    void appliesConfiguredDefaultsAndRankingAndTrimming() {
        when(embeddingPort.embed("任务")).thenReturn(new float[]{0.1f});
        when(store.recall(any(), any())).thenReturn(List.of(
                hit(1, 0.7, 0.9, 10, "abc"),
                hit(2, 0.9, 0.5, 10, "defgh")));

        var result = service.recall(RecallQuery.builder().query("任务").build());

        assertThat(result.getHits()).extracting(RecallHit::getId).containsExactly(2L, 1L);
        assertThat(result.isOmitted()).isFalse();
        assertThat(result.isDegraded()).isFalse();

        var captor = ArgumentCaptor.forClass(RecallQuery.class);
        verify(store).recall(any(), captor.capture());
        assertThat(captor.getValue().getTopK()).isEqualTo(5);
        assertThat(captor.getValue().getMinScore()).isEqualTo(0.55);
        assertThat(captor.getValue().getMaxChars()).isEqualTo(4000);
        assertThat(captor.getValue().getTypes())
                .containsExactly(MemoryType.SEMANTIC, MemoryType.EPISODIC);
    }

    @Test
    void omittedWhenBudgetTrimsContent() {
        when(embeddingPort.embed("任务")).thenReturn(new float[]{0.1f});
        when(store.recall(any(), any())).thenReturn(List.of(hit(1, 0.9, 0.9, 10, "abcdef")));

        var result = service.recall(RecallQuery.builder()
                .query("任务").maxChars(3).build());

        assertThat(result.getHits()).hasSize(1);
        assertThat(result.getHits().get(0).getValue()).isEqualTo("abc");
        assertThat(result.isOmitted()).isTrue();
    }

    @Test
    void storeUnavailableOrEmbeddingFailureIsDegraded() {
        when(store.isAvailable()).thenReturn(false);
        assertThat(service.recall(RecallQuery.builder().query("任务").build()).isDegraded()).isTrue();

        when(store.isAvailable()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenThrow(new IllegalStateException("embedding down"));
        assertThat(service.recall(RecallQuery.builder().query("任务").build()).isDegraded()).isTrue();
    }

    @Test
    void storeQueryFailureIsDegraded() {
        when(embeddingPort.embed("任务")).thenReturn(new float[]{0.1f});
        when(store.recall(any(), any())).thenThrow(new DataAccessResourceFailureException("db down"));

        var result = service.recall(RecallQuery.builder().query("任务").build());

        assertThat(result.getHits()).isEmpty();
        assertThat(result.isDegraded()).isTrue();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=RecallRankerTest,RecallBudgetTrimmerTest,DefaultLongTermMemoryServiceRecallTest test`

Expected: 编译失败，提示缺少 `RecallRanker` / `RecallBudgetTrimmer`，且 `recall` 仍为空实现导致断言失败。

- [x] **Step 3: 写排序器与预算裁剪器**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/RecallRanker.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.RecallHit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 召回排序：相似度 → 置信度 → 更新时间 → id；全序保证结果可复现。
 */
public final class RecallRanker {

    private RecallRanker() {
    }

    public static List<RecallHit> rank(List<RecallHit> hits, int limit) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        var sorted = new ArrayList<>(hits);
        sorted.sort(Comparator
                .comparingDouble(RecallHit::getScore).reversed()
                .thenComparing(Comparator.comparingDouble(RecallHit::getConfidence).reversed())
                .thenComparing(Comparator.comparingLong(RecallHit::getUpdatedAt).reversed())
                .thenComparing(Comparator.comparingLong(RecallHit::getId).reversed()));
        if (limit <= 0 || sorted.size() <= limit) {
            return sorted;
        }
        return new ArrayList<>(sorted.subList(0, limit));
    }
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/RecallBudgetTrimmer.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.RecallHit;

import java.util.ArrayList;
import java.util.List;

/**
 * 按字符预算裁剪召回内容：装不下时截断最后一条并标记 omitted，不静默丢弃整条。
 */
public final class RecallBudgetTrimmer {

    private RecallBudgetTrimmer() {
    }

    public static TrimResult trim(List<RecallHit> hits, int maxChars) {
        if (hits == null || hits.isEmpty()) {
            return new TrimResult(List.of(), false);
        }
        var budget = Math.max(1, maxChars);
        var kept = new ArrayList<RecallHit>();
        var used = 0;
        var omitted = false;
        for (var hit : hits) {
            var content = content(hit);
            if (used + content.length() <= budget) {
                kept.add(hit);
                used += content.length();
                continue;
            }
            var remaining = budget - used;
            if (remaining > 0) {
                kept.add(copyWithContent(hit, content.substring(0, remaining)));
            }
            omitted = true;
            break;
        }
        return new TrimResult(kept, omitted);
    }

    private static String content(RecallHit hit) {
        return hit == null || hit.getValue() == null ? "" : hit.getValue();
    }

    private static RecallHit copyWithContent(RecallHit hit, String value) {
        return RecallHit.builder()
                .type(hit.getType())
                .id(hit.getId())
                .memoryKey(hit.getMemoryKey())
                .value(value)
                .score(hit.getScore())
                .confidence(hit.getConfidence())
                .source(hit.getSource())
                .updatedAt(hit.getUpdatedAt())
                .evidence(hit.getEvidence() == null ? new ArrayList<>() : new ArrayList<>(hit.getEvidence()))
                .build();
    }

    public record TrimResult(List<RecallHit> hits, boolean omitted) {
    }
}
```

- [x] **Step 4: 替换 recall 空实现**

在 `DefaultLongTermMemoryService` 顶部加：

```java
    private static final int DEFAULT_RECALL_MAX_CHARS = 4000;
```

把 Task 6 的 `recall` 空实现替换为：

```java
    @Override
    public RecallResult recall(RecallQuery query) {
        if (!props.isEnabled() || query == null || StrUtil.isBlank(query.getQuery())) {
            return RecallResult.builder().degraded(false).build();
        }
        var types = normalizeTypes(query.getTypes());
        if (types.isEmpty()) {
            return RecallResult.builder().degraded(false).build();
        }
        if (!store.isAvailable()) {
            return RecallResult.builder().degraded(true).build();
        }
        float[] vector;
        try {
            vector = embed(query.getQuery());
        } catch (RuntimeException e) {
            log.warn("长期记忆查询嵌入失败（降级为空）: {}", e.getMessage());
            return RecallResult.builder().degraded(true).build();
        }
        var effective = RecallQuery.builder()
                .query(query.getQuery())
                .conversationId(query.getConversationId())
                .types(types)
                .topK(query.getTopK() > 0 ? query.getTopK() : props.getRecallTopK())
                .minScore(query.getMinScore() > 0 ? query.getMinScore() : props.getMinScore())
                .maxChars(query.getMaxChars() > 0 ? query.getMaxChars() : DEFAULT_RECALL_MAX_CHARS)
                .build();
        try {
            var ranked = RecallRanker.rank(store.recall(vector, effective), effective.getTopK());
            var trimmed = RecallBudgetTrimmer.trim(ranked, effective.getMaxChars());
            return RecallResult.builder()
                    .hits(trimmed.hits())
                    .omitted(trimmed.omitted())
                    .degraded(false)
                    .build();
        } catch (RuntimeException e) {
            log.warn("长期记忆召回失败（降级为空）: {}", e.getMessage());
            return RecallResult.builder().degraded(true).build();
        }
    }

    private static List<MemoryType> normalizeTypes(List<MemoryType> types) {
        if (types == null || types.isEmpty()) {
            return List.of(MemoryType.SEMANTIC, MemoryType.EPISODIC);
        }
        return types.stream()
                .filter(type -> type == MemoryType.SEMANTIC || type == MemoryType.EPISODIC)
                .distinct()
                .toList();
    }
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=RecallRankerTest,RecallBudgetTrimmerTest,DefaultLongTermMemoryServiceRecallTest test`

Expected: PASS（14 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/longterm/RecallRanker.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/RecallBudgetTrimmer.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryService.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/RecallRankerTest.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/RecallBudgetTrimmerTest.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceRecallTest.java
git commit -m "feat(memory): 实现长期记忆召回与预算裁剪"
```

---

## Task 8: 长期记忆查询、审计与删除

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceReadDeleteTest.java`

**Interfaces:**
- Produces: `DefaultLongTermMemoryService.get/query/audit/delete` 完整实现。
- Consumes: `LongTermMemoryStore.findById/query/findAudit/softDeleteRecordWithAudit/purgeRecordWithAudit`、`AuditEntries`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceReadDeleteTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DefaultLongTermMemoryServiceReadDeleteTest {

    private LongTermMemoryStore store;
    private DefaultLongTermMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        service = new DefaultLongTermMemoryService(store, mock(MemoryEmbeddingPort.class),
                new LongTermMemoryProperties());
    }

    private static MemoryRecord record() {
        return MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("增长 30%")
                .summary("增长 30%")
                .confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL)
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(100L)
                .updatedAt(200L)
                .build();
    }

    @Test
    void getAndQueryOnlyAcceptBusinessTypes() {
        when(store.findById(MemoryType.SEMANTIC, 10L)).thenReturn(Optional.of(record()));
        assertThat(service.get(MemoryType.SEMANTIC, 10L)).isPresent();
        assertThat(service.get(MemoryType.PREFERENCE, 10L)).isEmpty();
        assertThat(service.get(MemoryType.SEMANTIC, 0L)).isEmpty();

        var query = MemoryQuery.builder().type(MemoryType.SEMANTIC).build();
        when(store.query(query)).thenReturn(List.of(record()));
        assertThat(service.query(query)).hasSize(1);
        assertThat(service.query(MemoryQuery.builder().type(MemoryType.PREFERENCE).build())).isEmpty();
        assertThat(service.query(null)).isEmpty();
    }

    @Test
    void auditSupportsPreferenceAndRejectsInvalidInput() {
        var audit = AuditEntry.builder().auditId(20L).memoryType(MemoryType.PREFERENCE).build();
        when(store.findAudit(MemoryType.PREFERENCE, 5L)).thenReturn(List.of(audit));

        assertThat(service.audit(MemoryType.PREFERENCE, 5L)).containsExactly(audit);
        assertThat(service.audit(null, 5L)).isEmpty();
        assertThat(service.audit(MemoryType.SEMANTIC, 0L)).isEmpty();
    }

    @Test
    void softDeleteWritesDeleteAudit() {
        when(store.findById(MemoryType.SEMANTIC, 10L)).thenReturn(Optional.of(record()));
        when(store.softDeleteRecordWithAudit(eq(10L), anyLong(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(50L);
            return true;
        });

        var result = service.delete(MemoryType.SEMANTIC, 10L, "admin", "用户要求删除", false);

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        assertThat(result.getAuditId()).isEqualTo(50L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).softDeleteRecordWithAudit(eq(10L), anyLong(), captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.DELETE);
        assertThat(captor.getValue().getOldValue()).isEqualTo("增长 30%");
        assertThat(captor.getValue().getActor()).isEqualTo("admin");
        assertThat(captor.getValue().getReason()).isEqualTo("用户要求删除");
        verify(store, never()).purgeRecordWithAudit(anyLong(), any());
    }

    @Test
    void purgeWritesPurgeAudit() {
        when(store.findById(MemoryType.SEMANTIC, 10L)).thenReturn(Optional.of(record()));
        when(store.purgeRecordWithAudit(eq(10L), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(51L);
            return true;
        });

        var result = service.delete(MemoryType.SEMANTIC, 10L, "admin", "物理删除", true);

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.PURGED);
        assertThat(result.getAuditId()).isEqualTo(51L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).purgeRecordWithAudit(eq(10L), captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.PURGE);
    }

    @Test
    void deleteReturnsNotFoundForMissingOrPreferenceOrDeleted() {
        assertThat(service.delete(MemoryType.SEMANTIC, 10L, "admin", "x", false).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);
        assertThat(service.delete(MemoryType.PREFERENCE, 10L, "admin", "x", false).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);

        var deleted = record();
        deleted.setStatus(MemoryStatus.DELETED);
        when(store.findById(MemoryType.SEMANTIC, 10L)).thenReturn(Optional.of(deleted));
        assertThat(service.delete(MemoryType.SEMANTIC, 10L, "admin", "x", false).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);
    }

    @Test
    void deleteStoreFailureReturnsNotFoundWithReason() {
        when(store.findById(MemoryType.SEMANTIC, 10L)).thenReturn(Optional.of(record()));
        when(store.softDeleteRecordWithAudit(eq(10L), anyLong(), any()))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        var result = service.delete(MemoryType.SEMANTIC, 10L, "admin", "x", false);

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.NOT_FOUND);
        assertThat(result.getReason()).contains("存储不可用");
    }
}
```

- [x] **Step 2: 运行测试，确认失败**

Run: `mvn -q -Dtest=DefaultLongTermMemoryServiceReadDeleteTest test`

Expected: 失败（空实现返回 `not implemented` / 空结果）。

- [x] **Step 3: 替换 get/query/audit/delete 空实现**

删除 Task 6 的占位注释 `// ===== 读/删方法在 Task 7/8 替换；本任务先保留空实现保证编译 =====`，并把四个空实现替换为：

```java
    @Override
    public Optional<MemoryRecord> get(MemoryType type, long id) {
        if (type == null || type == MemoryType.PREFERENCE || id <= 0) {
            return Optional.empty();
        }
        return store.findById(type, id);
    }

    @Override
    public List<MemoryRecord> query(MemoryQuery query) {
        if (query == null || query.getType() == MemoryType.PREFERENCE) {
            return List.of();
        }
        return store.query(query);
    }

    @Override
    public List<AuditEntry> audit(MemoryType type, long id) {
        if (type == null || id <= 0) {
            return List.of();
        }
        return store.findAudit(type, id);
    }

    @Override
    public DeleteResult delete(MemoryType type, long id, String actor, String reason, boolean purge) {
        if (type == null || type == MemoryType.PREFERENCE || id <= 0) {
            return notFound("仅支持语义/情景记忆");
        }
        var current = store.findById(type, id);
        if (current.isEmpty() || current.get().getStatus() == MemoryStatus.DELETED) {
            return notFound("记录不存在或已删除");
        }
        var audit = AuditEntries.fromRecord(current.get(),
                purge ? AuditAction.PURGE : AuditAction.DELETE,
                StrUtil.blankToDefault(reason, purge ? "物理删除" : "软删除"),
                StrUtil.blankToDefault(actor, "admin"));
        try {
            var ok = purge
                    ? store.purgeRecordWithAudit(id, audit)
                    : store.softDeleteRecordWithAudit(id, System.currentTimeMillis(), audit);
            if (!ok) {
                return notFound("记录不存在或已删除");
            }
            return DeleteResult.builder()
                    .outcome(purge ? DeleteOutcome.PURGED : DeleteOutcome.SOFT_DELETED)
                    .auditId(audit.getAuditId())
                    .build();
        } catch (RuntimeException e) {
            log.warn("长期记忆删除失败: {}", e.getMessage());
            return notFound("存储不可用，删除未生效");
        }
    }

    private static DeleteResult notFound(String reason) {
        return DeleteResult.builder().outcome(DeleteOutcome.NOT_FOUND).reason(reason).build();
    }
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=DefaultLongTermMemoryServiceReadDeleteTest test`

Expected: PASS（6 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryService.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMemoryServiceReadDeleteTest.java
git commit -m "feat(memory): 实现长期记忆查询、审计与删除"
```

---

## Task 9: 用户偏好存储（user_preference + 审计）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStoreTest.java`

**Interfaces:**
- Produces:
  - `PreferenceStore.isAvailable(): boolean`
  - `findActive(MemoryScope scope, String ownerKey, String prefKey): Optional<UserPreference>`
  - `findById(long id): Optional<UserPreference>`
  - `loadActive(String conversationOwner, String globalOwner): List<UserPreference>`
  - `insertWithAudit(UserPreference, AuditEntry): UserPreference`
  - `updateWithAudit(UserPreference, AuditEntry): boolean`
  - `softDeleteWithAudit(long id, long deletedAt, AuditEntry): boolean`
  - `purgeWithAudit(long id, AuditEntry): boolean`
  - `findAudit(long id): List<AuditEntry>`
- Consumes: `AuditSql`（Task 3）、`UserPreference`、`AuditEntry`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStoreTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PreferenceStoreTest {

    private JdbcTemplate jdbcTemplate;
    private PreferenceStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new PreferenceStore(jdbcTemplate);
        ReflectionTestUtils.setField(store, "available", true);
    }

    private static UserPreference preference() {
        return UserPreference.builder()
                .id(20L)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("user-1")
                .prefKey("report.language")
                .prefValue("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build()))
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(100L)
                .updatedAt(200L)
                .build();
    }

    private static AuditEntry audit(AuditAction action) {
        return AuditEntry.builder()
                .memoryType(MemoryType.PREFERENCE)
                .memoryId(20L)
                .candidateId("cand-1")
                .memoryKey("report.language")
                .action(action)
                .oldValue("英文")
                .newValue("中文")
                .reason("测试")
                .actor("system")
                .createdAt(300L)
                .build();
    }

    private ResultSet preferenceRow() throws Exception {
        var rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(20L);
        when(rs.getString("scope")).thenReturn("GLOBAL");
        when(rs.getString("owner_key")).thenReturn("user-1");
        when(rs.getString("pref_key")).thenReturn("report.language");
        when(rs.getString("pref_value")).thenReturn("中文");
        when(rs.getDouble("confidence")).thenReturn(0.95);
        when(rs.getString("source")).thenReturn("USER_EXPLICIT");
        when(rs.getString("evidence")).thenReturn("[]");
        when(rs.getInt("version")).thenReturn(1);
        when(rs.getString("status")).thenReturn("ACTIVE");
        when(rs.getTimestamp("valid_from")).thenReturn(new Timestamp(100L));
        when(rs.getTimestamp("updated_at")).thenReturn(new Timestamp(200L));
        when(rs.getTimestamp("deleted_at")).thenReturn(null);
        return rs;
    }

    @Test
    void initSchemaCreatesPreferenceTableAndIndexes() {
        store.initSchema();

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, atLeast(3)).execute(sqlCaptor.capture());
        var allSql = String.join("\n", sqlCaptor.getAllValues());
        assertThat(allSql).contains("CREATE TABLE IF NOT EXISTS user_preference")
                .contains("uq_user_preference_active")
                .contains("idx_user_preference_query");
        assertThat(store.isAvailable()).isTrue();
    }

    @Test
    void insertAndUpdateWriteAuditInStore() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(20L, 30L);
        var insertAudit = audit(AuditAction.INSERT);
        var inserted = store.insertWithAudit(preference(), insertAudit);

        assertThat(inserted.getId()).isEqualTo(20L);
        assertThat(insertAudit.getAuditId()).isEqualTo(30L);

        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(31L);
        var updateAudit = audit(AuditAction.UPDATE);
        assertThat(store.updateWithAudit(preference(), updateAudit)).isTrue();
        assertThat(updateAudit.getAuditId()).isEqualTo(31L);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(3)).queryForObject(sqlCaptor.capture(), eq(Long.class), any(Object[].class));
        assertThat(sqlCaptor.getAllValues().get(0)).contains("INSERT INTO user_preference")
                .contains("RETURNING id");
        assertThat(sqlCaptor.getAllValues().get(1)).contains("'AUDIT'");
        assertThat(sqlCaptor.getAllValues().get(2)).contains("'AUDIT'");
    }

    @Test
    void softDeleteAndPurgeWriteAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(40L, 41L);

        var soft = audit(AuditAction.DELETE);
        var purge = audit(AuditAction.PURGE);
        assertThat(store.softDeleteWithAudit(20L, 500L, soft)).isTrue();
        assertThat(store.purgeWithAudit(20L, purge)).isTrue();
        assertThat(soft.getAuditId()).isEqualTo(40L);
        assertThat(purge.getAuditId()).isEqualTo(41L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findActiveAndFindByIdMapRows() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<UserPreference> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(preferenceRow(), 0));
                });

        assertThat(store.findActive(MemoryScope.GLOBAL, "user-1", "report.language")).isPresent();
        assertThat(store.findById(20L)).isPresent();
    }

    @Test
    @SuppressWarnings("unchecked")
    void loadActiveQueriesConversationAndGlobalOwners() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<UserPreference> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(preferenceRow(), 0));
                });

        var loaded = store.loadActive("conv-1", "user-1");

        assertThat(loaded).hasSize(1);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("(scope='CONVERSATION' AND owner_key=?)")
                .contains("(scope='GLOBAL' AND owner_key=?)")
                .contains("ORDER BY pref_key ASC, updated_at DESC");
        assertThat(argsCaptor.getValue()).containsExactly("conv-1", "user-1");
    }

    @Test
    void loadActiveWithBlankOwnerOmitsThatBranch() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        store.loadActive("conv-1", " ");

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("scope='CONVERSATION'")
                .doesNotContain("scope='GLOBAL'");
    }

    @Test
    @SuppressWarnings("unchecked")
    void readFailureDegradesAndWriteFailurePropagates() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThat(store.findActive(MemoryScope.GLOBAL, "user-1", "k")).isEmpty();
        assertThat(store.findById(1L)).isEmpty();
        assertThat(store.loadActive("conv-1", "user-1")).isEmpty();

        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThatThrownBy(() -> store.insertWithAudit(preference(), audit(AuditAction.INSERT)))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=PreferenceStoreTest test`

Expected: 编译失败，提示缺少 `PreferenceStore`。

- [x] **Step 3: 写 PreferenceStore**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStore.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 用户偏好非向量存储：user_preference 存当前值，变更/删除审计写 memory_record 的 AUDIT 行。
 */
@Slf4j
@Repository
public class PreferenceStore {

    static final String TABLE = "user_preference";
    private static final RowMapper<UserPreference> MAPPER = PreferenceStore::mapPreference;

    private final JdbcTemplate jdbcTemplate;
    private volatile boolean available = false;
    private final AtomicBoolean degradedLogged = new AtomicBoolean(false);

    public PreferenceStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void initSchema() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS user_preference (
                      id BIGSERIAL PRIMARY KEY,
                      scope VARCHAR(16) NOT NULL,
                      owner_key VARCHAR(128) NOT NULL,
                      pref_key VARCHAR(128) NOT NULL,
                      pref_value TEXT NOT NULL,
                      confidence DOUBLE PRECISION,
                      source VARCHAR(32) NOT NULL,
                      evidence JSONB,
                      version INT NOT NULL DEFAULT 1,
                      status VARCHAR(16) NOT NULL,
                      valid_from TIMESTAMPTZ,
                      updated_at TIMESTAMPTZ,
                      deleted_at TIMESTAMPTZ
                    )""");
            jdbcTemplate.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS uq_user_preference_active
                    ON user_preference (scope, owner_key, pref_key)
                    WHERE status='ACTIVE'""");
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_user_preference_query
                    ON user_preference (owner_key, status, scope, pref_key)""");
            this.available = true;
            log.info("用户偏好表初始化成功");
        } catch (DataAccessException e) {
            this.available = false;
            log.warn("用户偏好表初始化失败，偏好功能降级不可用（应用照常运行）: {}", e.getMessage());
        }
    }

    public boolean isAvailable() {
        return this.available;
    }

    public Optional<UserPreference> findActive(MemoryScope scope, String ownerKey, String prefKey) {
        if (!isAvailable() || scope == null || StrUtil.isBlank(ownerKey) || StrUtil.isBlank(prefKey)) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference
                WHERE status='ACTIVE' AND scope=? AND owner_key=? AND pref_key=?
                ORDER BY updated_at DESC LIMIT 1""";
        return queryOne(sql, scope.name(), ownerKey, prefKey);
    }

    public Optional<UserPreference> findById(long id) {
        if (!isAvailable() || id <= 0) {
            return Optional.empty();
        }
        var sql = """
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference WHERE id = ? LIMIT 1""";
        return queryOne(sql, id);
    }

    public List<UserPreference> loadActive(String conversationOwner, String globalOwner) {
        if (!isAvailable()) {
            return List.of();
        }
        var hasConversation = StrUtil.isNotBlank(conversationOwner);
        var hasGlobal = StrUtil.isNotBlank(globalOwner);
        if (!hasConversation && !hasGlobal) {
            return List.of();
        }
        var sql = new StringBuilder("""
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference
                WHERE status='ACTIVE' AND (""");
        var args = new ArrayList<Object>();
        if (hasConversation) {
            sql.append("(scope='CONVERSATION' AND owner_key=?)");
            args.add(conversationOwner);
        }
        if (hasGlobal) {
            if (hasConversation) {
                sql.append(" OR ");
            }
            sql.append("(scope='GLOBAL' AND owner_key=?)");
            args.add(globalOwner);
        }
        sql.append(") ORDER BY pref_key ASC, updated_at DESC");
        try {
            return jdbcTemplate.query(sql.toString(), MAPPER, args.toArray());
        } catch (DataAccessException e) {
            log.warn("用户偏好读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("loadActive");
            return List.of();
        }
    }

    @Transactional
    public UserPreference insertWithAudit(UserPreference preference, AuditEntry audit) {
        var sql = """
                INSERT INTO user_preference (scope, owner_key, pref_key, pref_value, confidence, source,
                  evidence, version, status, valid_from, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                RETURNING id""";
        var id = jdbcTemplate.queryForObject(sql, Long.class,
                preference.getScope().name(),
                preference.getOwnerKey(),
                preference.getPrefKey(),
                preference.getPrefValue(),
                preference.getConfidence(),
                preference.getSource().name(),
                json(preference.getEvidence()),
                preference.getVersion() <= 0 ? 1 : preference.getVersion(),
                preference.getStatus() == null ? MemoryStatus.ACTIVE.name() : preference.getStatus().name(),
                timestamp(preference.getValidFrom()),
                timestamp(preference.getUpdatedAt()));
        preference.setId(id == null ? 0L : id);
        audit.setMemoryId(preference.getId());
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return preference;
    }

    @Transactional
    public boolean updateWithAudit(UserPreference preference, AuditEntry audit) {
        var sql = """
                UPDATE user_preference SET pref_value=?, confidence=?, source=?, evidence=?::jsonb,
                  version=?, valid_from=?, updated_at=?
                WHERE id=? AND status='ACTIVE'""";
        var rows = jdbcTemplate.update(sql,
                preference.getPrefValue(),
                preference.getConfidence(),
                preference.getSource().name(),
                json(preference.getEvidence()),
                preference.getVersion(),
                timestamp(preference.getValidFrom()),
                timestamp(preference.getUpdatedAt()),
                preference.getId());
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(preference.getId());
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return true;
    }

    @Transactional
    public boolean softDeleteWithAudit(long id, long deletedAt, AuditEntry audit) {
        var rows = jdbcTemplate.update("""
                UPDATE user_preference SET status='DELETED', deleted_at=?
                WHERE id=? AND status='ACTIVE'""", timestamp(deletedAt), id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return true;
    }

    @Transactional
    public boolean purgeWithAudit(long id, AuditEntry audit) {
        var rows = jdbcTemplate.update("DELETE FROM user_preference WHERE id=?", id);
        if (rows == 0) {
            return false;
        }
        audit.setMemoryId(id);
        audit.setAuditId(AuditSql.insert(jdbcTemplate, audit));
        return true;
    }

    public List<AuditEntry> findAudit(long id) {
        if (!isAvailable() || id <= 0) {
            return List.of();
        }
        var sql = """
                SELECT id, memory_type, memory_id, candidate_id, memory_key, action,
                       old_value, new_value, decision_factors, reason, actor, created_at
                FROM memory_record
                WHERE record_type='AUDIT' AND memory_type='PREFERENCE' AND memory_id=?
                ORDER BY created_at ASC, id ASC""";
        try {
            return jdbcTemplate.query(sql, (rs, rowNum) -> AuditEntry.builder()
                    .auditId(rs.getLong("id"))
                    .memoryType(MemoryType.PREFERENCE)
                    .memoryId(id)
                    .candidateId(rs.getString("candidate_id"))
                    .memoryKey(rs.getString("memory_key"))
                    .action(enumOf(AuditAction.class, rs.getString("action")))
                    .oldValue(rs.getString("old_value"))
                    .newValue(rs.getString("new_value"))
                    .decisionFactors(readDecisionFactors(rs.getString("decision_factors")))
                    .reason(rs.getString("reason"))
                    .actor(rs.getString("actor"))
                    .createdAt(epoch(rs.getTimestamp("created_at")))
                    .build(), id);
        } catch (DataAccessException e) {
            log.warn("偏好审计读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("findAudit");
            return List.of();
        }
    }

    private Optional<UserPreference> queryOne(String sql, Object... args) {
        try {
            var rows = jdbcTemplate.query(sql, MAPPER, args);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
        } catch (DataAccessException e) {
            log.warn("用户偏好读取失败（降级为空）: {}", e.getMessage());
            degradeOnce("read");
            return Optional.empty();
        }
    }

    private static UserPreference mapPreference(ResultSet rs, int rowNum) throws SQLException {
        return UserPreference.builder()
                .id(rs.getLong("id"))
                .scope(enumOf(MemoryScope.class, rs.getString("scope")))
                .ownerKey(rs.getString("owner_key"))
                .prefKey(rs.getString("pref_key"))
                .prefValue(rs.getString("pref_value"))
                .confidence(rs.getDouble("confidence"))
                .source(enumOf(MemorySource.class, rs.getString("source")))
                .evidence(readEvidence(rs.getString("evidence")))
                .version(rs.getInt("version"))
                .status(enumOf(MemoryStatus.class, rs.getString("status")))
                .validFrom(epoch(rs.getTimestamp("valid_from")))
                .updatedAt(epoch(rs.getTimestamp("updated_at")))
                .deletedAt(rs.getTimestamp("deleted_at") == null
                        ? null : rs.getTimestamp("deleted_at").getTime())
                .build();
    }

    private static List<EvidenceRef> readEvidence(String json) {
        if (StrUtil.isBlank(json)) {
            return List.of();
        }
        try {
            return JSONUtil.toList(json, EvidenceRef.class);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static AuditEntry.DecisionFactors readDecisionFactors(String json) {
        if (StrUtil.isBlank(json)) {
            return null;
        }
        try {
            return JSONUtil.toBean(json, AuditEntry.DecisionFactors.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        if (StrUtil.isBlank(value)) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String json(Object value) {
        return value == null ? null : JSONUtil.toJsonStr(value);
    }

    private static Timestamp timestamp(long millis) {
        return new Timestamp(millis);
    }

    private static long epoch(Timestamp timestamp) {
        return timestamp == null ? 0L : timestamp.getTime();
    }

    private void degradeOnce(String op) {
        if (degradedLogged.compareAndSet(false, true)) {
            log.warn("用户偏好库不可用，读操作（{}）降级返回空结果", op);
        }
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=PreferenceStoreTest test`

Expected: PASS（7 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStore.java src/test/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStoreTest.java
git commit -m "feat(memory): 新增用户偏好非向量存储"
```

---

## Task 10: 用户偏好服务（加载优先级 + 写入 + 删除 + 审计）

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/PreferenceService.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceServiceTest.java`

**Interfaces:**
- Produces:
  - `PreferenceService.load(String conversationId, String userId): List<UserPreference>`
  - `apply(MemoryCandidate, AdmissionDecision): WriteResult`
  - `delete(long id, String actor, String reason, boolean purge): DeleteResult`
  - `audit(long id): List<AuditEntry>`
- Consumes: `PreferenceStore`、`PreferenceProperties`、`AuditEntries`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceServiceTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.PreferenceProperties;
import com.xtfcg.orchestraresearch.memory.storage.PreferenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DefaultPreferenceServiceTest {

    private PreferenceStore store;
    private PreferenceProperties props;
    private DefaultPreferenceService service;

    @BeforeEach
    void setUp() {
        store = mock(PreferenceStore.class);
        props = new PreferenceProperties();
        service = new DefaultPreferenceService(store, props);
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("以后报告都用中文").observedAt(1L).build();
    }

    private static MemoryCandidate candidate() {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .ownerKey("conv-1")
                .memoryKey("report.language")
                .value("中文")
                .summary("报告默认中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(200L)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static AdmissionDecision accepted() {
        return AdmissionDecision.builder()
                .candidateId("cand-1").accepted(true)
                .outcome(AdmissionOutcome.ACCEPT).reason("全部规则通过").decidedAt(1L).build();
    }

    private static UserPreference preference(long id, MemoryScope scope, String owner, String value) {
        return UserPreference.builder()
                .id(id).scope(scope).ownerKey(owner)
                .prefKey("report.language").prefValue(value)
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .version(1).status(MemoryStatus.ACTIVE).validFrom(100L).updatedAt(200L)
                .build();
    }

    @Test
    void loadDisabledOrBlankReturnsEmpty() {
        props.setEnabled(false);
        assertThat(service.load("conv-1", null)).isEmpty();
        props.setEnabled(true);
        assertThat(service.load(" ", null)).isEmpty();
        verifyNoInteractions(store);
    }

    @Test
    void loadPrefersConversationScopeOverGlobal() {
        when(store.loadActive("conv-1", "conv-1")).thenReturn(List.of(
                preference(1, MemoryScope.GLOBAL, "conv-1", "英文"),
                preference(2, MemoryScope.CONVERSATION, "conv-1", "中文")));

        var loaded = service.load("conv-1", null);

        assertThat(loaded).hasSize(1);
        assertThat(loaded.get(0).getPrefValue()).isEqualTo("中文");
    }

    @Test
    void loadResolvesGlobalOwnerByUserIdThenDefaultOwnerThenConversation() {
        when(store.loadActive(anyString(), anyString())).thenReturn(List.of());

        service.load("conv-1", "user-9");
        verify(store).loadActive("conv-1", "user-9");

        props.setDefaultOwner("single-user");
        service.load("conv-1", null);
        verify(store).loadActive("conv-1", "single-user");

        props.setDefaultOwner("");
        service.load("conv-1", null);
        verify(store, times(1)).loadActive("conv-1", "conv-1");
    }

    @Test
    void applyInsertsPreferenceAndAudit() {
        when(store.findActive(MemoryScope.GLOBAL, "conv-1", "report.language"))
                .thenReturn(Optional.empty());
        when(store.insertWithAudit(any(), any())).thenAnswer(invocation -> {
            UserPreference pref = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(1);
            pref.setId(20L);
            audit.setAuditId(30L);
            return pref;
        });

        var result = service.apply(candidate(), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        assertThat(result.getMemoryId()).isEqualTo(20L);
        assertThat(result.getAuditId()).isEqualTo(30L);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).insertWithAudit(any(), auditCaptor.capture());
        assertThat(auditCaptor.getValue().getMemoryType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("中文");
    }

    @Test
    void applyUpdatesExistingPreference() {
        when(store.findActive(MemoryScope.GLOBAL, "conv-1", "report.language"))
                .thenReturn(Optional.of(preference(20L, MemoryScope.GLOBAL, "conv-1", "英文")));
        when(store.updateWithAudit(any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(31L);
            return true;
        });

        var result = service.apply(candidate(), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        assertThat(result.getMemoryId()).isEqualTo(20L);
        assertThat(result.getVersion()).isEqualTo(2);
        var auditCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).updateWithAudit(any(), auditCaptor.capture());
        assertThat(auditCaptor.getValue().getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(auditCaptor.getValue().getOldValue()).isEqualTo("英文");
        assertThat(auditCaptor.getValue().getNewValue()).isEqualTo("中文");
    }

    @Test
    void applyRejectsWrongTypeOrTemporaryOrNonExplicit() {
        var wrongType = candidate();
        wrongType.setType(MemoryType.SEMANTIC);
        assertThat(service.apply(wrongType, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        var temporary = candidate();
        temporary.setTemporary(true);
        assertThat(service.apply(temporary, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        var inferred = candidate();
        inferred.setSource(MemorySource.MODEL_INFERENCE);
        assertThat(service.apply(inferred, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        var project = candidate();
        project.setScope(MemoryScope.PROJECT);
        assertThat(service.apply(project, accepted()).getOutcome()).isEqualTo(WriteOutcome.REJECTED_POLICY);

        verifyNoInteractions(store);
    }

    @Test
    void applyStoreFailureReturnsFailed() {
        when(store.findActive(any(), anyString(), anyString())).thenReturn(Optional.empty());
        when(store.insertWithAudit(any(), any()))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(service.apply(candidate(), accepted()).getOutcome()).isEqualTo(WriteOutcome.FAILED);
    }

    @Test
    void deleteSoftAndPurgeWriteAudit() {
        when(store.findById(20L)).thenReturn(Optional.of(
                preference(20L, MemoryScope.GLOBAL, "conv-1", "中文")));
        when(store.softDeleteWithAudit(eq(20L), anyLong(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(40L);
            return true;
        });
        when(store.purgeWithAudit(eq(20L), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(41L);
            return true;
        });

        var soft = service.delete(20L, "admin", "用户要求删除", false);
        var purge = service.delete(20L, "admin", "物理删除", true);

        assertThat(soft.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        assertThat(soft.getAuditId()).isEqualTo(40L);
        assertThat(purge.getOutcome()).isEqualTo(DeleteOutcome.PURGED);
        assertThat(purge.getAuditId()).isEqualTo(41L);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(store).softDeleteWithAudit(eq(20L), anyLong(), captor.capture());
        assertThat(captor.getValue().getMemoryType()).isEqualTo(MemoryType.PREFERENCE);
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.DELETE);
    }

    @Test
    void deleteNotFoundAndAuditDelegation() {
        assertThat(service.delete(99L, "admin", "x", false).getOutcome())
                .isEqualTo(DeleteOutcome.NOT_FOUND);

        var audit = AuditEntry.builder()
                .auditId(50L).memoryType(MemoryType.PREFERENCE).action(AuditAction.UPDATE).build();
        when(store.findAudit(20L)).thenReturn(List.of(audit));
        assertThat(service.audit(20L)).containsExactly(audit);
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=DefaultPreferenceServiceTest test`

Expected: 编译失败，提示缺少 `PreferenceService` / `DefaultPreferenceService`。

- [x] **Step 3: 写接口与默认实现**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/PreferenceService.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;

import java.util.List;

/** 用户偏好服务：独立于向量记忆，固定注入时按 scope 优先级取值。 */
public interface PreferenceService {

    List<UserPreference> load(String conversationId, String userId);

    WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision);

    DeleteResult delete(long id, String actor, String reason, boolean purge);

    List<AuditEntry> audit(long id);
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceService.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.PreferenceProperties;
import com.xtfcg.orchestraresearch.memory.storage.PreferenceStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 默认偏好服务：CONVERSATION > GLOBAL；只写 USER_EXPLICIT；变更/删除审计写 memory_record。
 */
@Slf4j
@Service
public class DefaultPreferenceService implements PreferenceService {

    private final PreferenceStore store;
    private final PreferenceProperties props;

    public DefaultPreferenceService(PreferenceStore store, PreferenceProperties props) {
        this.store = store;
        this.props = props;
    }

    @Override
    public List<UserPreference> load(String conversationId, String userId) {
        if (!props.isEnabled() || StrUtil.isBlank(conversationId)) {
            return List.of();
        }
        var globalOwner = StrUtil.isNotBlank(userId)
                ? userId
                : StrUtil.blankToDefault(props.getDefaultOwner(), conversationId);
        var byKey = new LinkedHashMap<String, UserPreference>();
        for (var preference : store.loadActive(conversationId, globalOwner)) {
            if (preference == null || StrUtil.isBlank(preference.getPrefKey())) {
                continue;
            }
            var existing = byKey.get(preference.getPrefKey());
            if (existing == null || priority(preference.getScope()) > priority(existing.getScope())) {
                byKey.put(preference.getPrefKey(), preference);
            }
        }
        return byKey.values().stream()
                .sorted(Comparator.comparing(UserPreference::getPrefKey))
                .toList();
    }

    @Override
    public WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision) {
        if (!props.isEnabled()) {
            return policy("用户偏好未启用");
        }
        if (candidate == null || decision == null || !decision.isAccepted()) {
            return policy("未准入候选不得写入");
        }
        if (candidate.getType() != MemoryType.PREFERENCE) {
            return policy("仅接受偏好候选");
        }
        if (candidate.getSource() != MemorySource.USER_EXPLICIT) {
            return policy("偏好只接受 USER_EXPLICIT");
        }
        if (candidate.isTemporary()) {
            return policy("临时偏好不写入偏好表");
        }
        if (candidate.getScope() != MemoryScope.CONVERSATION
                && candidate.getScope() != MemoryScope.GLOBAL) {
            return policy("偏好作用域仅支持 CONVERSATION/GLOBAL");
        }
        if (StrUtil.isBlank(candidate.getMemoryKey())) {
            return policy("偏好缺少 prefKey");
        }
        var ownerKey = resolveOwnerKey(candidate);
        if (StrUtil.isBlank(ownerKey)) {
            return policy("偏好缺少 ownerKey");
        }
        try {
            var current = store.findActive(candidate.getScope(), ownerKey, candidate.getMemoryKey());
            if (current.isEmpty()) {
                var preference = toPreference(candidate, ownerKey, null);
                var audit = AuditEntries.fromPreference(candidate, null, AuditAction.INSERT,
                        null, preference.getPrefValue(), "偏好准入通过");
                var inserted = store.insertWithAudit(preference, audit);
                return WriteResult.builder()
                        .outcome(WriteOutcome.INSERTED)
                        .memoryId(inserted.getId())
                        .version(inserted.getVersion())
                        .auditId(audit.getAuditId())
                        .reason("写入成功")
                        .build();
            }
            var preference = toPreference(candidate, ownerKey, current.get());
            var audit = AuditEntries.fromPreference(candidate, preference.getId(), AuditAction.UPDATE,
                    current.get().getPrefValue(), preference.getPrefValue(), "偏好更新");
            var updated = store.updateWithAudit(preference, audit);
            return updated
                    ? WriteResult.builder()
                    .outcome(WriteOutcome.UPDATED)
                    .memoryId(preference.getId())
                    .version(preference.getVersion())
                    .auditId(audit.getAuditId())
                    .reason("更新成功")
                    .build()
                    : failed("更新未生效");
        } catch (RuntimeException e) {
            log.warn("用户偏好写入失败（不影响主任务）: {}", e.getMessage());
            return failed("写入失败: " + e.getMessage());
        }
    }

    @Override
    public DeleteResult delete(long id, String actor, String reason, boolean purge) {
        if (id <= 0) {
            return notFound("偏好不存在");
        }
        var current = store.findById(id);
        if (current.isEmpty() || current.get().getStatus() == MemoryStatus.DELETED) {
            return notFound("偏好不存在或已删除");
        }
        var audit = AuditEntries.fromPreferenceRecord(current.get(),
                purge ? AuditAction.PURGE : AuditAction.DELETE,
                StrUtil.blankToDefault(reason, purge ? "物理删除" : "软删除"),
                StrUtil.blankToDefault(actor, "admin"));
        try {
            var ok = purge
                    ? store.purgeWithAudit(id, audit)
                    : store.softDeleteWithAudit(id, System.currentTimeMillis(), audit);
            if (!ok) {
                return notFound("偏好不存在或已删除");
            }
            return DeleteResult.builder()
                    .outcome(purge ? DeleteOutcome.PURGED : DeleteOutcome.SOFT_DELETED)
                    .auditId(audit.getAuditId())
                    .build();
        } catch (RuntimeException e) {
            log.warn("用户偏好删除失败: {}", e.getMessage());
            return notFound("存储不可用，删除未生效");
        }
    }

    @Override
    public List<AuditEntry> audit(long id) {
        return id <= 0 ? List.of() : store.findAudit(id);
    }

    private UserPreference toPreference(MemoryCandidate candidate, String ownerKey,
                                        UserPreference current) {
        var now = System.currentTimeMillis();
        var observedAt = candidate.getObservedAt() > 0 ? candidate.getObservedAt() : now;
        return UserPreference.builder()
                .id(current == null ? null : current.getId())
                .scope(candidate.getScope())
                .ownerKey(ownerKey)
                .prefKey(candidate.getMemoryKey())
                .prefValue(StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()))
                .confidence(candidate.getConfidence())
                .source(MemorySource.USER_EXPLICIT)
                .evidence(new ArrayList<>(safe(candidate.getEvidence())))
                .version(current == null ? 1 : current.getVersion() + 1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(observedAt)
                .updatedAt(now)
                .build();
    }

    private String resolveOwnerKey(MemoryCandidate candidate) {
        if (candidate.getScope() == MemoryScope.CONVERSATION) {
            return StrUtil.blankToDefault(candidate.getOriginConversationId(), candidate.getOwnerKey());
        }
        var fallback = StrUtil.isNotBlank(props.getDefaultOwner())
                ? props.getDefaultOwner() : candidate.getOriginConversationId();
        return StrUtil.blankToDefault(fallback, "default-owner");
    }

    private static int priority(MemoryScope scope) {
        return scope == MemoryScope.CONVERSATION ? 2 : scope == MemoryScope.GLOBAL ? 1 : 0;
    }

    private static WriteResult policy(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.REJECTED_POLICY).reason(reason).build();
    }

    private static WriteResult failed(String reason) {
        return WriteResult.builder().outcome(WriteOutcome.FAILED).reason(reason).build();
    }

    private static DeleteResult notFound(String reason) {
        return DeleteResult.builder().outcome(DeleteOutcome.NOT_FOUND).reason(reason).build();
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
```

- [x] **Step 4: 运行测试**

Run: `mvn -q -Dtest=DefaultPreferenceServiceTest test`

Expected: PASS（9 个测试）。

- [x] **Step 5: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/longterm/PreferenceService.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceService.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceServiceTest.java
git commit -m "feat(memory): 实现用户偏好服务"
```

---

## Task 11: 保留期清理（情景记忆 + 审计）

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMaintenanceService.java`
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMaintenanceService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreCleanupTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMaintenanceServiceTest.java`

**Interfaces:**
- Produces:
  - `LongTermMemoryStore.purgeExpiredEpisodic(long cutoff): int`
  - `LongTermMemoryStore.purgeExpiredAudit(long cutoff): int`
  - `LongTermMaintenanceService.cleanup(): CleanupReport`
- Consumes: `CleanupReport`、`LongTermMemoryProperties`。

- [x] **Step 1: 写失败测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreCleanupTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.storage;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class LongTermMemoryStoreCleanupTest {

    private JdbcTemplate jdbcTemplate;
    private LongTermMemoryStore store;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        store = new LongTermMemoryStore(jdbcTemplate, new VectorStoreConfig.EmbeddingModelConfig());
        ReflectionTestUtils.setField(store, "available", true);
    }

    @Test
    void purgeExpiredEpisodicDeletesAndWritesPurgeAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(3);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(60L);

        assertThat(store.purgeExpiredEpisodic(5000L)).isEqualTo(3);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("DELETE FROM memory_record")
                .contains("record_type='EPISODIC'")
                .contains("updated_at < ?");

        var auditSqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).queryForObject(auditSqlCaptor.capture(), eq(Long.class), argsCaptor.capture());
        assertThat(auditSqlCaptor.getValue()).contains("'AUDIT'");
        assertThat(argsCaptor.getValue()).contains("EPISODIC", "PURGE");
        assertThat(argsCaptor.getValue()[8]).isEqualTo("清理过期情景记忆 3 条");
    }

    @Test
    void purgeExpiredAuditDeletesAndWritesPurgeAudit() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(4);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(61L);

        assertThat(store.purgeExpiredAudit(6000L)).isEqualTo(4);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), any(Object[].class));
        assertThat(sqlCaptor.getValue()).contains("DELETE FROM memory_record")
                .contains("record_type='AUDIT'")
                .contains("created_at < ?");
    }

    @Test
    void zeroRemovedSkipsAuditAndFailurePropagates() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(0);

        assertThat(store.purgeExpiredEpisodic(1L)).isZero();
        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Long.class), any(Object[].class));

        when(jdbcTemplate.update(anyString(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThatThrownBy(() -> store.purgeExpiredAudit(1L))
                .isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    void cleanupReturnsZeroWhenUnavailable() {
        ReflectionTestUtils.setField(store, "available", false);

        assertThat(store.purgeExpiredEpisodic(1L)).isZero();
        assertThat(store.purgeExpiredAudit(1L)).isZero();
        verifyNoInteractions(jdbcTemplate);
    }
}
```

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMaintenanceServiceTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class DefaultLongTermMaintenanceServiceTest {

    private LongTermMemoryStore store;
    private LongTermMemoryProperties props;
    private DefaultLongTermMaintenanceService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        props = new LongTermMemoryProperties();
        service = new DefaultLongTermMaintenanceService(store, props);
        when(store.isAvailable()).thenReturn(true);
    }

    @Test
    void cleanupUsesConfiguredRetentionAndReturnsCounts() {
        var cutoffs = new ArrayList<Long>();
        when(store.purgeExpiredEpisodic(anyLong())).thenAnswer(invocation -> {
            cutoffs.add(invocation.getArgument(0));
            return 3;
        });
        when(store.purgeExpiredAudit(anyLong())).thenAnswer(invocation -> {
            cutoffs.add(invocation.getArgument(0));
            return 4;
        });
        var before = System.currentTimeMillis();

        var report = service.cleanup();

        assertThat(report.getRemovedEpisodic()).isEqualTo(3);
        assertThat(report.getRemovedAudit()).isEqualTo(4);
        assertThat(cutoffs).hasSize(2);
        var eighteenDaysMillis = 180L * 24 * 60 * 60 * 1000;
        var threeSixtyFiveDaysMillis = 365L * 24 * 60 * 60 * 1000;
        assertThat(cutoffs.get(0)).isBetween(before - eighteenDaysMillis - 1000,
                System.currentTimeMillis() - eighteenDaysMillis + 1000);
        assertThat(cutoffs.get(1)).isBetween(before - threeSixtyFiveDaysMillis - 1000,
                System.currentTimeMillis() - threeSixtyFiveDaysMillis + 1000);
    }

    @Test
    void nonPositiveRetentionSkipsAndUnavailableReturnsZero() {
        props.setEpisodicRetentionDays(0);
        props.setAuditRetentionDays(-1);

        var report = service.cleanup();

        assertThat(report.getRemovedEpisodic()).isZero();
        assertThat(report.getRemovedAudit()).isZero();
        verify(store, never()).purgeExpiredEpisodic(anyLong());
        verify(store, never()).purgeExpiredAudit(anyLong());

        when(store.isAvailable()).thenReturn(false);
        assertThat(service.cleanup().getRemovedEpisodic()).isZero();
    }

    @Test
    void storeFailureReturnsPartialCounts() {
        when(store.purgeExpiredEpisodic(anyLong())).thenReturn(2);
        when(store.purgeExpiredAudit(anyLong())).thenThrow(new RuntimeException("db down"));

        var report = service.cleanup();

        assertThat(report.getRemovedEpisodic()).isEqualTo(2);
        assertThat(report.getRemovedAudit()).isZero();
    }
}
```

- [x] **Step 2: 运行测试，确认编译失败**

Run: `mvn -q -Dtest=LongTermMemoryStoreCleanupTest,DefaultLongTermMaintenanceServiceTest test`

Expected: 编译失败，提示缺少 `purgeExpiredEpisodic` / `LongTermMaintenanceService`。

- [x] **Step 3: 在 LongTermMemoryStore 中补清理方法**

在 `insertAudit` 方法之后补：

```java
    @Transactional
    public int purgeExpiredEpisodic(long cutoff) {
        if (!isAvailable()) {
            return 0;
        }
        var removed = jdbcTemplate.update("""
                DELETE FROM memory_record
                WHERE record_type='EPISODIC' AND updated_at < ?""", timestamp(cutoff));
        if (removed > 0) {
            insertAudit(AuditEntry.builder()
                    .memoryType(MemoryType.EPISODIC)
                    .action(AuditAction.PURGE)
                    .reason("清理过期情景记忆 " + removed + " 条")
                    .actor("system")
                    .createdAt(System.currentTimeMillis())
                    .build());
        }
        return removed;
    }

    @Transactional
    public int purgeExpiredAudit(long cutoff) {
        if (!isAvailable()) {
            return 0;
        }
        var removed = jdbcTemplate.update("""
                DELETE FROM memory_record
                WHERE record_type='AUDIT' AND created_at < ?""", timestamp(cutoff));
        if (removed > 0) {
            insertAudit(AuditEntry.builder()
                    .action(AuditAction.PURGE)
                    .reason("清理过期审计记录 " + removed + " 条")
                    .actor("system")
                    .createdAt(System.currentTimeMillis())
                    .build());
        }
        return removed;
    }
```

- [x] **Step 4: 写维护服务**

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMaintenanceService.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.CleanupReport;

/** 长期记忆保留期清理。 */
public interface LongTermMaintenanceService {

    CleanupReport cleanup();
}
```

Create `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMaintenanceService.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.CleanupReport;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;

/** 默认保留期清理：删除过期情景记忆与审计行，清理动作本身写 PURGE 审计。 */
@Slf4j
@Service
public class DefaultLongTermMaintenanceService implements LongTermMaintenanceService {

    private final LongTermMemoryStore store;
    private final LongTermMemoryProperties props;

    public DefaultLongTermMaintenanceService(LongTermMemoryStore store,
                                             LongTermMemoryProperties props) {
        this.store = store;
        this.props = props;
    }

    @Override
    public CleanupReport cleanup() {
        if (!store.isAvailable()) {
            return CleanupReport.builder().build();
        }
        var now = System.currentTimeMillis();
        var removedEpisodic = 0;
        var removedAudit = 0;
        if (props.getEpisodicRetentionDays() > 0) {
            try {
                removedEpisodic = store.purgeExpiredEpisodic(
                        now - Duration.ofDays(props.getEpisodicRetentionDays()).toMillis());
            } catch (RuntimeException e) {
                log.warn("过期情景记忆清理失败: {}", e.getMessage());
            }
        }
        if (props.getAuditRetentionDays() > 0) {
            try {
                removedAudit = store.purgeExpiredAudit(
                        now - Duration.ofDays(props.getAuditRetentionDays()).toMillis());
            } catch (RuntimeException e) {
                log.warn("过期审计清理失败: {}", e.getMessage());
            }
        }
        return CleanupReport.builder()
                .removedEpisodic(removedEpisodic)
                .removedAudit(removedAudit)
                .build();
    }
}
```

- [x] **Step 5: 运行测试**

Run: `mvn -q -Dtest=LongTermMemoryStoreCleanupTest,DefaultLongTermMaintenanceServiceTest test`

Expected: PASS（7 个测试）。

- [x] **Step 6: 提交**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStore.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMaintenanceService.java src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMaintenanceService.java src/test/java/com/xtfcg/orchestraresearch/memory/storage/LongTermMemoryStoreCleanupTest.java src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultLongTermMaintenanceServiceTest.java
git commit -m "feat(memory): 实现长期记忆保留期清理"
```

---

## Task 12: 场景验收（冲突、偏好、审计回放）

**Files:**
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMemoryScenarioTest.java`

**Interfaces:**
- Consumes: `DefaultLongTermMemoryService`、`DefaultPreferenceService`、`LongTermMemoryStore`、`PreferenceStore`、`AuditEntries`。

- [x] **Step 1: 写场景测试**

Create `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMemoryScenarioTest.java`:

```java
package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.config.PreferenceProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import com.xtfcg.orchestraresearch.memory.storage.PreferenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 设计稿 §8.7 的四类演示：低可信新值被拒、同可信新值按时间胜出、偏好更新、审计回放。
 */
class LongTermMemoryScenarioTest {

    private LongTermMemoryStore longTermStore;
    private PreferenceStore preferenceStore;
    private MemoryEmbeddingPort embeddingPort;
    private DefaultLongTermMemoryService longTermService;
    private DefaultPreferenceService preferenceService;

    @BeforeEach
    void setUp() {
        longTermStore = mock(LongTermMemoryStore.class);
        preferenceStore = mock(PreferenceStore.class);
        embeddingPort = mock(MemoryEmbeddingPort.class);
        longTermService = new DefaultLongTermMemoryService(longTermStore, embeddingPort,
                new LongTermMemoryProperties());
        preferenceService = new DefaultPreferenceService(preferenceStore,
                new PreferenceProperties());
        when(longTermStore.isAvailable()).thenReturn(true);
        when(embeddingPort.embed(anyString())).thenReturn(new float[]{0.1f, 0.2f});
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.TOOL_RESULT).ref("s1").observedAt(1L).build();
    }

    private static MemoryCandidate candidate(MemorySource source, double confidence, long observedAt) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("候选值")
                .summary("候选值")
                .confidence(confidence)
                .source(source)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(observedAt)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    private static MemoryRecord current(MemorySource source, double confidence, long validFrom) {
        return MemoryRecord.builder()
                .id(10L)
                .recordType(MemoryRecordType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value("当前值")
                .confidence(confidence)
                .source(source)
                .version(1)
                .status(MemoryStatus.ACTIVE)
                .validFrom(validFrom)
                .updatedAt(validFrom)
                .build();
    }

    private static AdmissionDecision accepted() {
        return AdmissionDecision.builder()
                .candidateId("cand-1").accepted(true)
                .outcome(AdmissionOutcome.ACCEPT).reason("全部规则通过").decidedAt(1L).build();
    }

    @Test
    void lowTrustNewValueIsRejectedAndAudited() {
        when(longTermStore.findActiveSemantic(any(), anyString(), anyString()))
                .thenReturn(Optional.of(current(MemorySource.USER_EXPLICIT, 0.9, 100L)));
        when(longTermStore.insertAudit(any())).thenReturn(1L);

        var result = longTermService.apply(
                candidate(MemorySource.VERIFIED_TOOL, 0.99, 200L), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.REJECTED_CONFLICT);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(longTermStore).insertAudit(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(captor.getValue().getReason()).contains("来源可信度低于当前值");
    }

    @Test
    void sameTrustNewerObservationWinsAndAuditsUpdate() {
        when(longTermStore.findActiveSemantic(any(), anyString(), anyString()))
                .thenReturn(Optional.of(current(MemorySource.VERIFIED_TOOL, 0.9, 100L)));
        when(longTermStore.updateRecordWithAudit(any(), any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(2);
            audit.setAuditId(2L);
            return true;
        });

        var result = longTermService.apply(
                candidate(MemorySource.VERIFIED_TOOL, 0.9, 200L), accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.UPDATED);
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(longTermStore).updateRecordWithAudit(any(), any(), captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(captor.getValue().getOldValue()).isEqualTo("当前值");
        assertThat(captor.getValue().getNewValue()).isEqualTo("候选值");
    }

    @Test
    void preferenceInsertThenUpdateAndAuditReplay() {
        var candidate = MemoryCandidate.builder()
                .candidateId("cand-pref")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .memoryKey("report.language")
                .value("中文")
                .summary("中文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build()))
                .temporary(false)
                .observedAt(100L)
                .originConversationId("conv-1")
                .build();

        when(preferenceStore.findActive(MemoryScope.GLOBAL, "conv-1", "report.language"))
                .thenReturn(Optional.empty());
        when(preferenceStore.insertWithAudit(any(), any())).thenAnswer(invocation -> {
            UserPreference pref = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(1);
            pref.setId(20L);
            audit.setAuditId(3L);
            return pref;
        });

        var inserted = preferenceService.apply(candidate, accepted());
        assertThat(inserted.getOutcome()).isEqualTo(WriteOutcome.INSERTED);

        var existing = UserPreference.builder()
                .id(20L).scope(MemoryScope.GLOBAL).ownerKey("conv-1")
                .prefKey("report.language").prefValue("中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .version(1).status(MemoryStatus.ACTIVE).validFrom(100L).updatedAt(100L)
                .build();
        when(preferenceStore.findActive(MemoryScope.GLOBAL, "conv-1", "report.language"))
                .thenReturn(Optional.of(existing));
        when(preferenceStore.updateWithAudit(any(), any())).thenAnswer(invocation -> {
            AuditEntry audit = invocation.getArgument(1);
            audit.setAuditId(4L);
            return true;
        });
        candidate = MemoryCandidate.builder()
                .candidateId("cand-pref")
                .type(MemoryType.PREFERENCE)
                .scope(MemoryScope.GLOBAL)
                .memoryKey("report.language")
                .value("英文")
                .summary("英文")
                .confidence(0.95)
                .source(MemorySource.USER_EXPLICIT)
                .evidence(List.of(EvidenceRef.builder()
                        .kind(EvidenceKind.MESSAGE).ref("msg-1").observedAt(1L).build()))
                .temporary(false)
                .observedAt(200L)
                .originConversationId("conv-1")
                .build();

        var updated = preferenceService.apply(candidate, accepted());
        assertThat(updated.getOutcome()).isEqualTo(WriteOutcome.UPDATED);

        var insertAudit = AuditEntry.builder()
                .auditId(3L).memoryType(MemoryType.PREFERENCE).memoryId(20L)
                .memoryKey("report.language").action(AuditAction.INSERT).newValue("中文").build();
        var updateAudit = AuditEntry.builder()
                .auditId(4L).memoryType(MemoryType.PREFERENCE).memoryId(20L)
                .memoryKey("report.language").action(AuditAction.UPDATE)
                .oldValue("中文").newValue("英文").build();
        when(preferenceStore.findAudit(20L)).thenReturn(List.of(insertAudit, updateAudit));

        assertThat(preferenceService.audit(20L))
                .extracting(AuditEntry::getAction)
                .containsExactly(AuditAction.INSERT, AuditAction.UPDATE);
    }

    @Test
    void softDeleteThenAuditReplay() {
        when(longTermStore.findById(MemoryType.SEMANTIC, 10L))
                .thenReturn(Optional.of(current(MemorySource.VERIFIED_TOOL, 0.9, 100L)));
        when(longTermStore.softDeleteRecordWithAudit(eq(10L), anyLong(), any()))
                .thenAnswer(invocation -> {
                    AuditEntry audit = invocation.getArgument(2);
                    audit.setAuditId(5L);
                    return true;
                });

        var result = longTermService.delete(MemoryType.SEMANTIC, 10L, "admin", "用户要求删除", false);

        assertThat(result.getOutcome()).isEqualTo(DeleteOutcome.SOFT_DELETED);
        var insert = AuditEntry.builder().auditId(1L).memoryType(MemoryType.SEMANTIC)
                .memoryId(10L).action(AuditAction.INSERT).build();
        var delete = AuditEntry.builder().auditId(5L).memoryType(MemoryType.SEMANTIC)
                .memoryId(10L).action(AuditAction.DELETE).build();
        when(longTermStore.findAudit(MemoryType.SEMANTIC, 10L)).thenReturn(List.of(insert, delete));

        assertThat(longTermService.audit(MemoryType.SEMANTIC, 10L))
                .extracting(AuditEntry::getAction)
                .containsExactly(AuditAction.INSERT, AuditAction.DELETE);
    }
}
```

- [x] **Step 2: 运行测试**

Run: `mvn -q -Dtest=LongTermMemoryScenarioTest test`

Expected: PASS（4 个测试）。

- [x] **Step 3: 提交**

```bash
git add src/test/java/com/xtfcg/orchestraresearch/memory/longterm/LongTermMemoryScenarioTest.java
git commit -m "test(memory): 覆盖长期记忆冲突、偏好与审计场景"
```

---

## Final Verification

- [x] `mvn -q -DskipTests compile` → BUILD SUCCESS。
- [x] 运行 Stage 5 定向测试：

```bash
mvn -q -Dtest=LongTermQueryDtoJsonTest,LongTermMemoryPropertiesTest,PreferencePropertiesTest,LongTermMemoryStoreWriteTest,LongTermMemoryStoreReadTest,LongTermMemoryStoreCleanupTest,SemanticConflictResolverTest,AuditEntriesTest,DefaultMemoryEmbeddingPortTest,DefaultLongTermMemoryServiceWriteTest,RecallRankerTest,RecallBudgetTrimmerTest,DefaultLongTermMemoryServiceRecallTest,DefaultLongTermMemoryServiceReadDeleteTest,PreferenceStoreTest,DefaultPreferenceServiceTest,DefaultLongTermMaintenanceServiceTest,LongTermMemoryScenarioTest test
```

Expected: 全部 PASS。

- [x] 上下文装配回归：`mvn -q -Dtest=MigrationCheckTest test` → PASS（新增 `@Repository` / `@Service` 能被 Spring 装配；库不可用时 Store 自动降级）。
- [x] `git status --short` → 只包含本阶段新增/修改文件，无意外改动。
- [x] 检查运行时未接线：`grep -r "memory.longterm" src/main/java/com/xtfcg/orchestraresearch/agent` → 无匹配（Stage 6 才接线）。
- [x] 检查旧路径未改动：`git diff --name-only` 不包含 `ResearchMemoryService.java` / `ResearchMemoryStore.java` / `ConsolidatingChatMemory.java` / Agent 文件。
- [x] 检查 `LongTermMemoryService` 无占位实现：`grep -n "not implemented" src/main/java/com/xtfcg/orchestraresearch/memory/longterm` → 无匹配。
- [x] 检查 `user_preference` DDL 无 `embedding`：`grep -n "embedding" src/main/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStore.java` → 无匹配。
- [x] 检查审计查询强制过滤审计行：`LongTermMemoryStore.findAudit` 与 `PreferenceStore.findAudit` 的 SQL 都包含 `record_type='AUDIT'`。
- [x] 检查召回不返回偏好：`LongTermMemoryStore.recall` 的类型过滤只放行 `SEMANTIC/EPISODIC`。
- [x] 检查本阶段没有新增 `research_memory` 写入：新代码只操作 `memory_record` 与 `user_preference`。
- [x] 检查六类准入场景与长期落库的衔接：Task 6/12 覆盖 `REJECTED_POLICY`（未准入/偏好误投）、`REJECTED_CONFLICT`（冲突落败）、`DUPLICATE`（同任务情景）、`INSERTED/UPDATED`（正常写入）；被拒绝候选由 `auditRejection` 写 `REJECT` 审计。



