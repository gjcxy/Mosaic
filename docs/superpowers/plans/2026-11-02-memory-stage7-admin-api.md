# 记忆模块 v2 第七阶段（调试 REST、演示接口与收尾）实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 补齐记忆模块 v2 的最后一块：默认关闭的调试/演示 REST、旧类清理与偏好写入的 `userId` 归属，并用定向测试锁定行为。

**Architecture:** `memory.admin` 新增两个薄服务：`MemoryAdminService` 只做各层查询/删除委托，`MemoryDemoService` 只做纯规则演示（合并 / 准入 / 冲突），都不写业务数据、不调用 LLM。`MemoryAdminController` 用 `@ConditionalOnProperty` 控制注册，默认关闭。旧 `ConsolidatingChatMemory` / `RedisChatMemoryRepository` / `ResearchMemoryService` / `ResearchMemoryStore` 只读兼容期结束，直接删除；`research_memory` 表与一次性迁移保留。偏好在 `MemoryCandidate` 上增加服务端填充的 `userId`，`DefaultTaskMemoryCoordinator` 写入，`DefaultPreferenceService` 按 `userId → default-owner → originConversationId` 解析 GLOBAL 归属。

**Tech Stack:** Java 17 · Spring Boot 3.5.14 · Spring AI 1.1.2 · Spring MVC（MockMvc）· Spring Data Redis · Spring JDBC（JdbcTemplate）· PostgreSQL + pgvector · Lombok · Hutool JSON · JUnit 5 · Mockito · AssertJ

## Global Constraints

- Java 17；Spring Boot 3.5.14；Spring AI 1.1.2；沿用 Stage 1-6 已提交的 `memory.api` 与存储契约。
- 调试/演示接口默认关闭：`@ConditionalOnProperty(prefix = "xtfcg.ai.memory.debug-api", name = "enabled", havingValue = "true")`；生产不注册。
- 演示接口不依赖真实 LLM / embedding / 数据库：只调用 `WorkingMemoryMerger`、`AdmissionService`、`SemanticConflictResolver`；冲突演示返回的审计条目 `persisted=false`，不落库。
- 删除接口必须带非空 `reason`；`purge=true` 才物理删除，默认软删除。
- `MemoryAdminService` 只读各层 + 委托删除；不得写业务数据、不得调用 LLM。Agent 仍只依赖 `memory.api`。
- 偏好 GLOBAL 归属固定为 `userId → default-owner → originConversationId`；调用方自报的 `ownerKey` 不参与写入归属。
- 旧 `research_memory` 表与 `LongTermMemoryStore.migrateLegacyResearchMemory` 保留；只删除旧 Java 类与旧配置 `long-term.top-k`。
- 注释与提交信息从简，提交信息用中文；每个 Task 的 commit 步骤必须先得到用户确认。
- 只跑受影响的测试，不跑全量 `mvn test`。
- 工作目录：`D:\springcloud-demo\OrchestraResearch`；命令使用 Git Bash 语法。

## 文件结构

```text
src/main/java/com/xtfcg/orchestraresearch/
├── memory/
│   ├── admin/
│   │   ├── MemoryAdminService.java          # 查询/删除委托（新建）
│   │   ├── MemoryDemoService.java           # 合并/准入/冲突演示（新建）
│   │   └── MemoryAdminController.java       # REST + 条件注册（新建）
│   ├── api/MemoryCandidate.java             # 增加 userId（修改）
│   ├── longterm/PreferenceService.java      # 增加 query（修改）
│   ├── longterm/DefaultPreferenceService.java
│   ├── storage/PreferenceStore.java         # 增加 queryActive（修改）
│   └── lifecycle/DefaultTaskMemoryCoordinator.java  # 写入 userId（修改）
├── rag/store/PgVectorRepository.java        # 更新旧表注释（修改）
src/main/resources/application.yaml          # debug-api 开关、清理 top-k（修改）
src/test/java/com/xtfcg/orchestraresearch/memory/
├── admin/MemoryAdminServiceTest.java        # 新建
├── admin/MemoryDemoServiceTest.java         # 新建
├── admin/MemoryAdminControllerTest.java     # 新建
├── admin/MemoryAdminControllerConditionTest.java  # 新建
├── longterm/DefaultPreferenceServiceTest.java
├── lifecycle/DefaultTaskMemoryCoordinatorTest.java
├── storage/PreferenceStoreTest.java
├── api/LongTermDtoJsonTest.java
└── MessageUtilTest.java                     # 清理旧类常量引用（修改）
docs/superpowers/STATUS.md                   # 收尾同步（修改）
docs/superpowers/specs/2026-10-18-memory-architecture-design.md  # 契约/状态（修改）
README.md                                    # 新接口与 userId 行为（修改）
```

---

## Task 1: 偏好管理查询（`PreferenceService.query`）

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/PreferenceService.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceService.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStore.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStoreTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceServiceTest.java`

**Interfaces:**
- Produces: `List<UserPreference> PreferenceService.query(MemoryScope scope, String ownerKey)`
- Produces: `List<UserPreference> PreferenceStore.queryActive(MemoryScope scope, String ownerKey)`
- Consumes: `PreferenceStore.MAPPER`、`PreferenceStore.isAvailable()`（现有）

- [ ] **Step 1: 写失败的 Store 测试**

在 `PreferenceStoreTest` 末尾追加：

```java
    @Test
    @SuppressWarnings("unchecked")
    void queryActiveFiltersByOwnerAndOptionalScope() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    RowMapper<UserPreference> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(preferenceRow(), 0));
                });

        var loaded = store.queryActive(MemoryScope.GLOBAL, "user-1");

        assertThat(loaded).hasSize(1);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertThat(sqlCaptor.getValue())
                .contains("WHERE status='ACTIVE' AND owner_key=?")
                .contains("AND scope=?")
                .contains("ORDER BY scope ASC, pref_key ASC");
        assertThat(argsCaptor.getValue()).containsExactly("user-1", "GLOBAL");
    }

    @Test
    void queryActiveWithBlankOwnerReturnsEmpty() {
        assertThat(store.queryActive(MemoryScope.GLOBAL, " ")).isEmpty();
        verifyNoInteractions(jdbcTemplate);
    }
```

- [ ] **Step 2: 运行 Store 测试确认失败**

```bash
mvn -q -Dtest=PreferenceStoreTest test
```

Expected: 编译失败，`queryActive` 方法不存在。

- [ ] **Step 3: 实现 `PreferenceStore.queryActive`**

在 `PreferenceStore` 的 `loadActive` 方法之后插入：

```java
    public List<UserPreference> queryActive(MemoryScope scope, String ownerKey) {
        if (!isAvailable() || StrUtil.isBlank(ownerKey)) {
            return List.of();
        }
        var sql = new StringBuilder("""
                SELECT id, scope, owner_key, pref_key, pref_value, confidence, source,
                       evidence, version, status, valid_from, updated_at, deleted_at
                FROM user_preference
                WHERE status='ACTIVE' AND owner_key=?""");
        var args = new ArrayList<Object>();
        args.add(ownerKey);
        if (scope != null) {
            sql.append(" AND scope=?");
            args.add(scope.name());
        }
        sql.append(" ORDER BY scope ASC, pref_key ASC");
        try {
            return jdbcTemplate.query(sql.toString(), MAPPER, args.toArray());
        } catch (DataAccessException e) {
            log.warn("用户偏好查询失败（降级为空）: {}", e.getMessage());
            degradeOnce("queryActive");
            return List.of();
        }
    }
```

- [ ] **Step 4: 写失败的服务测试**

在 `DefaultPreferenceServiceTest` 末尾追加：

```java
    @Test
    void queryDelegatesUnlessDisabled() {
        var preference = preference(1, MemoryScope.GLOBAL, "user-1", "中文");
        when(store.queryActive(MemoryScope.GLOBAL, "user-1")).thenReturn(List.of(preference));

        assertThat(service.query(MemoryScope.GLOBAL, "user-1")).containsExactly(preference);

        props.setEnabled(false);
        assertThat(service.query(MemoryScope.GLOBAL, "user-1")).isEmpty();
        verify(store, times(1)).queryActive(MemoryScope.GLOBAL, "user-1");
    }
```

- [ ] **Step 5: 运行服务测试确认失败**

```bash
mvn -q -Dtest=DefaultPreferenceServiceTest test
```

Expected: 编译失败，`query` 方法不存在。

- [ ] **Step 6: 实现服务接口与默认实现**

在 `PreferenceService` 的 `load` 之后加：

```java
    List<UserPreference> query(MemoryScope scope, String ownerKey);
```

在 `DefaultPreferenceService` 的 `load` 方法之后加：

```java
    @Override
    public List<UserPreference> query(MemoryScope scope, String ownerKey) {
        if (!props.isEnabled() || StrUtil.isBlank(ownerKey)) {
            return List.of();
        }
        return store.queryActive(scope, ownerKey);
    }
```

- [ ] **Step 7: 运行测试确认通过**

```bash
mvn -q -Dtest=PreferenceStoreTest,DefaultPreferenceServiceTest test
```

Expected: 全部 PASS。

- [ ] **Step 8: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/longterm/PreferenceService.java \
        src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceService.java \
        src/main/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStore.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/storage/PreferenceStoreTest.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceServiceTest.java
git commit -m "feat(memory): 增加偏好管理查询"
```

---

## Task 2: 管理读/删服务 `MemoryAdminService`

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminServiceTest.java`

**Interfaces:**
- Consumes: `SessionMemoryService.load`、`WorkingMemoryService.loadAll/restore`、`WorkingMemoryMerger.merge`、`LongTermMemoryService.query/audit/delete`、`PreferenceService.query/audit/delete`
- Produces: `MemoryAdminService.session/task/partitions/queryLongTerm/longTermAudit/deleteLongTerm/queryPreferences/deletePreference/preferenceAudit`
- Produces: `MemoryAdminService.TaskDebugView(TaskState state, ResumeView resumeView, List<OmittedPartition> omittedPartitions, List<String> mergedGroupIds)`

- [ ] **Step 1: 写失败测试**

创建 `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminServiceTest.java`：

```java
package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MemoryAdminServiceTest {

    private SessionMemoryService sessionMemoryService;
    private WorkingMemoryService workingMemoryService;
    private LongTermMemoryService longTermMemoryService;
    private PreferenceService preferenceService;
    private MemoryAdminService service;

    @BeforeEach
    void setUp() {
        sessionMemoryService = mock(SessionMemoryService.class);
        workingMemoryService = mock(WorkingMemoryService.class);
        longTermMemoryService = mock(LongTermMemoryService.class);
        preferenceService = mock(PreferenceService.class);
        service = new MemoryAdminService(sessionMemoryService, workingMemoryService,
                new WorkingMemoryMerger(new WorkingMemoryProperties()),
                longTermMemoryService, preferenceService);
    }

    @Test
    void sessionAndPartitionsDelegate() {
        var state = SessionState.builder().conversationId("conv-1").build();
        var partitions = List.of(GroupPartition.builder().build());
        when(sessionMemoryService.load("conv-1")).thenReturn(state);
        when(workingMemoryService.loadAll("task-1")).thenReturn(partitions);

        assertThat(service.session("conv-1")).isSameAs(state);
        assertThat(service.partitions("task-1")).isSameAs(partitions);
    }

    @Test
    void taskReturnsMergedStateResumeViewAndOmittedPartitions() {
        var root = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("root").build())
                .round(0).ordinal(0).seq(1).status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("目标").build())
                .updatedAt(1L).build();
        var incompatible = GroupPartition.builder()
                .schemaVersion("0")
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("solo#1").build())
                .build();
        var view = ResumeView.builder().targetTask("目标").build();
        when(workingMemoryService.loadAll("task-1")).thenReturn(List.of(root, incompatible));
        when(workingMemoryService.restore("task-1")).thenReturn(Optional.of(view));

        var result = service.task("task-1");

        assertThat(result.state().getGoal()).isEqualTo("目标");
        assertThat(result.resumeView()).isSameAs(view);
        assertThat(result.omittedPartitions())
                .extracting(WorkingMemoryMergeResult.OmittedPartition::getGroupId)
                .containsExactly("solo#1");
        assertThat(result.mergedGroupIds()).containsExactly("root");
    }

    @Test
    void longTermOperationsDelegate() {
        var query = MemoryQuery.builder().build();
        var record = MemoryRecord.builder().id(1L).build();
        var audit = AuditEntry.builder().auditId(2L).build();
        var deleted = DeleteResult.builder().outcome(DeleteOutcome.SOFT_DELETED).build();
        when(longTermMemoryService.query(query)).thenReturn(List.of(record));
        when(longTermMemoryService.audit(MemoryType.SEMANTIC, 1L)).thenReturn(List.of(audit));
        when(longTermMemoryService.delete(MemoryType.SEMANTIC, 1L, "admin", "清理", false))
                .thenReturn(deleted);

        assertThat(service.queryLongTerm(query)).containsExactly(record);
        assertThat(service.longTermAudit(MemoryType.SEMANTIC, 1L)).containsExactly(audit);
        assertThat(service.deleteLongTerm(MemoryType.SEMANTIC, 1L, "admin", "清理", false))
                .isSameAs(deleted);
    }

    @Test
    void preferenceOperationsDelegate() {
        var preference = UserPreference.builder().id(3L).build();
        var audit = AuditEntry.builder().auditId(4L).build();
        var deleted = DeleteResult.builder().outcome(DeleteOutcome.PURGED).build();
        when(preferenceService.query(MemoryScope.GLOBAL, "user-1")).thenReturn(List.of(preference));
        when(preferenceService.audit(3L)).thenReturn(List.of(audit));
        when(preferenceService.delete(3L, "admin", "清理", true)).thenReturn(deleted);

        assertThat(service.queryPreferences(MemoryScope.GLOBAL, "user-1"))
                .containsExactly(preference);
        assertThat(service.preferenceAudit(3L)).containsExactly(audit);
        assertThat(service.deletePreference(3L, "admin", "清理", true)).isSameAs(deleted);
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

```bash
mvn -q -Dtest=MemoryAdminServiceTest test
```

Expected: 编译失败，`MemoryAdminService` 不存在。

- [ ] **Step 3: 实现 `MemoryAdminService`**

创建 `src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminService.java`：

```java
package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 记忆调试读取与删除：只读各层，删除委托服务层；不写业务数据、不调用 LLM。
 */
@Service
public class MemoryAdminService {

    private final SessionMemoryService sessionMemoryService;
    private final WorkingMemoryService workingMemoryService;
    private final WorkingMemoryMerger workingMemoryMerger;
    private final LongTermMemoryService longTermMemoryService;
    private final PreferenceService preferenceService;

    public MemoryAdminService(SessionMemoryService sessionMemoryService,
                              WorkingMemoryService workingMemoryService,
                              WorkingMemoryMerger workingMemoryMerger,
                              LongTermMemoryService longTermMemoryService,
                              PreferenceService preferenceService) {
        this.sessionMemoryService = sessionMemoryService;
        this.workingMemoryService = workingMemoryService;
        this.workingMemoryMerger = workingMemoryMerger;
        this.longTermMemoryService = longTermMemoryService;
        this.preferenceService = preferenceService;
    }

    public SessionState session(String conversationId) {
        return sessionMemoryService.load(conversationId);
    }

    public TaskDebugView task(String taskId) {
        var merged = workingMemoryMerger.merge(workingMemoryService.loadAll(taskId));
        return new TaskDebugView(merged.getState(),
                workingMemoryService.restore(taskId).orElse(null),
                merged.getOmittedPartitions(),
                merged.getMergedGroupIds());
    }

    public List<GroupPartition> partitions(String taskId) {
        return workingMemoryService.loadAll(taskId);
    }

    public List<MemoryRecord> queryLongTerm(MemoryQuery query) {
        return longTermMemoryService.query(query);
    }

    public List<AuditEntry> longTermAudit(MemoryType type, long id) {
        return longTermMemoryService.audit(type, id);
    }

    public DeleteResult deleteLongTerm(MemoryType type, long id, String actor, String reason, boolean purge) {
        return longTermMemoryService.delete(type, id, actor, reason, purge);
    }

    public List<UserPreference> queryPreferences(MemoryScope scope, String ownerKey) {
        return preferenceService.query(scope, ownerKey);
    }

    public DeleteResult deletePreference(long id, String actor, String reason, boolean purge) {
        return preferenceService.delete(id, actor, reason, purge);
    }

    public List<AuditEntry> preferenceAudit(long id) {
        return preferenceService.audit(id);
    }

    public record TaskDebugView(TaskState state,
                                ResumeView resumeView,
                                List<WorkingMemoryMergeResult.OmittedPartition> omittedPartitions,
                                List<String> mergedGroupIds) {
    }
}
```

- [ ] **Step 4: 运行测试确认通过**

```bash
mvn -q -Dtest=MemoryAdminServiceTest test
```

Expected: 4 个用例全部 PASS。

- [ ] **Step 5: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminService.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminServiceTest.java
git commit -m "feat(memory): 新增记忆管理查询服务"
```

---

## Task 3: 演示服务 `MemoryDemoService`

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryDemoService.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryDemoServiceTest.java`

**Interfaces:**
- Consumes: `WorkingMemoryMerger.merge`、`AdmissionService.evaluate`、`SemanticConflictResolver.resolve`、`AuditEntries.fromCandidate`
- Produces: `WorkingMemoryMergeResult merge(List<GroupPartition>)`
- Produces: `PromotionResult promote(List<MemoryCandidate>, SessionState)`
- Produces: `ConflictDemoResult conflict(MemoryRecord, MemoryCandidate)`

- [ ] **Step 1: 写失败测试**

创建 `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryDemoServiceTest.java`：

```java
package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.config.WorkingMemoryProperties;
import com.xtfcg.orchestraresearch.memory.promotion.AdmissionService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class MemoryDemoServiceTest {

    private AdmissionService admissionService;
    private MemoryDemoService service;

    @BeforeEach
    void setUp() {
        admissionService = mock(AdmissionService.class);
        service = new MemoryDemoService(
                new WorkingMemoryMerger(new WorkingMemoryProperties()), admissionService);
    }

    private static EvidenceRef evidence() {
        return EvidenceRef.builder()
                .kind(EvidenceKind.MESSAGE).ref("msg-1").quote("依据").observedAt(1L).build();
    }

    private static MemoryCandidate semantic(String value, MemorySource source, double confidence,
                                            long observedAt) {
        return MemoryCandidate.builder()
                .candidateId("cand-1")
                .type(MemoryType.SEMANTIC)
                .scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1")
                .memoryKey("market.size")
                .value(value)
                .summary(value)
                .confidence(confidence)
                .source(source)
                .evidence(List.of(evidence()))
                .temporary(false)
                .observedAt(observedAt)
                .originTaskId("task-1")
                .originConversationId("conv-1")
                .build();
    }

    @Test
    void mergeUsesDeterministicMerger() {
        var root = GroupPartition.builder()
                .identity(GroupPartition.Identity.builder()
                        .conversationId("conv-1").taskId("task-1").groupId("root").build())
                .round(0).ordinal(0).seq(1).status(PartitionStatus.RUNNING)
                .state(PartialTaskState.builder().goal("目标").build())
                .updatedAt(1L).build();

        var result = service.merge(List.of(root));

        assertThat(result.getState().getGoal()).isEqualTo("目标");
        assertThat(result.getMergedGroupIds()).containsExactly("root");
    }

    @Test
    void promotionEvaluatesEveryCandidateAndSkipsNulls() {
        var first = semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 1L);
        var second = semantic("旧值", MemorySource.VERIFIED_TOOL, 0.9, 2L);
        var session = SessionState.builder().conversationId("conv-1").build();
        when(admissionService.evaluate(first, session)).thenReturn(decision("cand-1", true));
        when(admissionService.evaluate(second, session)).thenReturn(decision("cand-1", false));

        var result = service.promote(Arrays.asList(first, null, second), session);

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.acceptedCandidates()).containsExactly(first);
    }

    @Test
    void promotionUsesEmptySessionWhenMissing() {
        var candidate = semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 1L);
        when(admissionService.evaluate(eq(candidate), any(SessionState.class)))
                .thenReturn(decision("cand-1", true));

        service.promote(List.of(candidate), null);

        verify(admissionService).evaluate(eq(candidate), any(SessionState.class));
    }

    @Test
    void conflictWithoutCurrentValueIsInsert() {
        var result = service.conflict(null, semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 10L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).isEqualTo("无当前值");
        assertThat(result.auditEntry().getAction()).isEqualTo(AuditAction.INSERT);
        assertThat(result.persisted()).isFalse();
    }

    @Test
    void conflictLosingCandidateIsReject() {
        var current = MemoryRecord.builder()
                .id(10L).value("旧值").source(MemorySource.USER_EXPLICIT)
                .confidence(0.9).validFrom(20L).build();

        var result = service.conflict(current,
                semantic("新值", MemorySource.VERIFIED_TOOL, 0.99, 30L));

        assertThat(result.candidateWins()).isFalse();
        assertThat(result.reason()).isEqualTo("来源可信度低于当前值");
        assertThat(result.auditEntry().getAction()).isEqualTo(AuditAction.REJECT);
        assertThat(result.auditEntry().getMemoryId()).isEqualTo(10L);
    }

    @Test
    void conflictWinningCandidateIsUpdate() {
        var current = MemoryRecord.builder()
                .id(10L).value("旧值").source(MemorySource.VERIFIED_TOOL)
                .confidence(0.9).validFrom(10L).build();

        var result = service.conflict(current,
                semantic("新值", MemorySource.VERIFIED_TOOL, 0.9, 20L));

        assertThat(result.candidateWins()).isTrue();
        assertThat(result.reason()).isEqualTo("观察时间更新");
        assertThat(result.auditEntry().getAction()).isEqualTo(AuditAction.UPDATE);
        assertThat(result.auditEntry().getOldValue()).isEqualTo("旧值");
        assertThat(result.auditEntry().getNewValue()).isEqualTo("新值");
    }

    private static AdmissionDecision decision(String candidateId, boolean accepted) {
        return AdmissionDecision.builder()
                .candidateId(candidateId)
                .accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .reason("测试")
                .decidedAt(1L)
                .build();
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

```bash
mvn -q -Dtest=MemoryDemoServiceTest test
```

Expected: 编译失败，`MemoryDemoService` 不存在。

- [ ] **Step 3: 实现 `MemoryDemoService`**

创建 `src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryDemoService.java`：

```java
package com.xtfcg.orchestraresearch.memory.admin;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.longterm.AuditEntries;
import com.xtfcg.orchestraresearch.memory.longterm.SemanticConflictResolver;
import com.xtfcg.orchestraresearch.memory.promotion.AdmissionService;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMerger;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 记忆演示：合并 / 准入 / 冲突裁决全部走纯规则，不写库、不调用 LLM，结果可重复。
 */
@Service
public class MemoryDemoService {

    private final WorkingMemoryMerger merger;
    private final AdmissionService admissionService;

    public MemoryDemoService(WorkingMemoryMerger merger, AdmissionService admissionService) {
        this.merger = merger;
        this.admissionService = admissionService;
    }

    public WorkingMemoryMergeResult merge(List<GroupPartition> partitions) {
        return merger.merge(partitions);
    }

    public PromotionResult promote(List<MemoryCandidate> candidates, SessionState session) {
        var safeSession = session == null ? SessionState.builder().build() : session;
        var items = new ArrayList<PromotionResult.PromotionItem>();
        for (var candidate : candidates == null ? List.<MemoryCandidate>of() : candidates) {
            if (candidate == null) {
                continue;
            }
            items.add(PromotionResult.PromotionItem.builder()
                    .candidate(candidate)
                    .decision(admissionService.evaluate(candidate, safeSession))
                    .build());
        }
        return PromotionResult.builder().items(items).build();
    }

    public ConflictDemoResult conflict(MemoryRecord current, MemoryCandidate candidate) {
        if (candidate == null) {
            return new ConflictDemoResult(false, "候选为空", null, false);
        }
        var resolution = SemanticConflictResolver.resolve(current, candidate);
        var action = current == null
                ? AuditAction.INSERT
                : resolution.candidateWins() ? AuditAction.UPDATE : AuditAction.REJECT;
        var audit = AuditEntries.fromCandidate(candidate, action,
                current == null ? null : current.getId(),
                current == null ? null : current.getValue(),
                StrUtil.blankToDefault(candidate.getValue(), candidate.getSummary()),
                resolution.reason(), "demo");
        return new ConflictDemoResult(resolution.candidateWins(), resolution.reason(), audit, false);
    }

    public record ConflictDemoResult(boolean candidateWins,
                                     String reason,
                                     AuditEntry auditEntry,
                                     boolean persisted) {
    }
}
```

- [ ] **Step 4: 运行测试确认通过**

```bash
mvn -q -Dtest=MemoryDemoServiceTest test
```

Expected: 6 个用例全部 PASS。

- [ ] **Step 5: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryDemoService.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryDemoServiceTest.java
git commit -m "feat(memory): 新增记忆演示服务"
```

---

## Task 4: 调试 REST 控制器与开关

**Files:**
- Create: `src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminController.java`
- Modify: `src/main/resources/application.yaml`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminControllerTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminControllerConditionTest.java`

**Interfaces:**
- Consumes: `MemoryAdminService`、`MemoryDemoService`
- Produces: `/api/memory/sessions/{conversationId}`
- Produces: `/api/memory/tasks/{taskId}`、`/api/memory/tasks/{taskId}/partitions`
- Produces: `/api/memory/long-term`、`/api/memory/long-term/{type}/{id}/audit`、`DELETE /api/memory/long-term/{type}/{id}`
- Produces: `/api/memory/preferences`、`DELETE /api/memory/preferences/{id}`、`/api/memory/preferences/{id}/audit`
- Produces: `/api/memory/demo/{merge,promotion,conflict}`

- [ ] **Step 1: 写失败的控制器测试**

创建 `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminControllerTest.java`：

```java
package com.xtfcg.orchestraresearch.memory.admin;

import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MemoryAdminControllerTest {

    private MemoryAdminService adminService;
    private MemoryDemoService demoService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        adminService = mock(MemoryAdminService.class);
        demoService = mock(MemoryDemoService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new MemoryAdminController(adminService, demoService)).build();
    }

    @Test
    void sessionEndpointReturnsState() throws Exception {
        when(adminService.session("conv-1")).thenReturn(SessionState.builder()
                .conversationId("conv-1").rollingSummary("摘要").build());

        mockMvc.perform(get("/api/memory/sessions/conv-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value("conv-1"))
                .andExpect(jsonPath("$.rollingSummary").value("摘要"));
    }

    @Test
    void longTermQueryMapsAliasesAndClampsLimit() throws Exception {
        when(adminService.queryLongTerm(any())).thenReturn(List.of());

        mockMvc.perform(get("/api/memory/long-term")
                        .param("type", "SEMANTIC")
                        .param("scope", "GLOBAL")
                        .param("ownerKey", "user-1")
                        .param("key", "report.language")
                        .param("query", "中文")
                        .param("limit", "999"))
                .andExpect(status().isOk());

        var captor = ArgumentCaptor.forClass(MemoryQuery.class);
        verify(adminService).queryLongTerm(captor.capture());
        var query = captor.getValue();
        assertThat(query.getType()).isEqualTo(MemoryType.SEMANTIC);
        assertThat(query.getScope()).isEqualTo(MemoryScope.GLOBAL);
        assertThat(query.getOwnerKey()).isEqualTo("user-1");
        assertThat(query.getMemoryKey()).isEqualTo("report.language");
        assertThat(query.getKeyword()).isEqualTo("中文");
        assertThat(query.getLimit()).isEqualTo(200);
        assertThat(query.getOffset()).isZero();
    }

    @Test
    void deleteLongTermRequiresReason() throws Exception {
        mockMvc.perform(delete("/api/memory/long-term/SEMANTIC/10")
                        .param("reason", " "))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(adminService);
    }

    @Test
    void deleteLongTermNotFoundReturns404() throws Exception {
        when(adminService.deleteLongTerm(MemoryType.SEMANTIC, 10L, "admin", "清理", false))
                .thenReturn(DeleteResult.builder()
                        .outcome(DeleteOutcome.NOT_FOUND).reason("不存在").build());

        mockMvc.perform(delete("/api/memory/long-term/SEMANTIC/10")
                        .param("reason", "清理"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.outcome").value("NOT_FOUND"));
    }

    @Test
    void preferencesRequireOwnerKey() throws Exception {
        mockMvc.perform(get("/api/memory/preferences").param("ownerKey", " "))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(adminService);
    }

    @Test
    void demosDelegate() throws Exception {
        when(demoService.merge(any())).thenReturn(WorkingMemoryMergeResult.builder()
                .state(TaskState.builder().goal("目标").build()).build());
        when(demoService.promote(any(), any())).thenReturn(PromotionResult.builder().build());
        when(demoService.conflict(any(), any())).thenReturn(
                new MemoryDemoService.ConflictDemoResult(true, "无当前值", null, false));

        mockMvc.perform(post("/api/memory/demo/merge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state.goal").value("目标"));

        mockMvc.perform(post("/api/memory/demo/promotion")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidates\":[{\"type\":\"SEMANTIC\",\"value\":\"v\"}]}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/memory/demo/conflict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"candidate\":{\"type\":\"SEMANTIC\",\"value\":\"新值\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidateWins").value(true))
                .andExpect(jsonPath("$.persisted").value(false));

        verify(demoService).merge(any());
        verify(demoService).promote(any(), any());
        verify(demoService).conflict(any(), any());
    }
}
```

创建 `src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminControllerConditionTest.java`：

```java
package com.xtfcg.orchestraresearch.memory.admin;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class MemoryAdminControllerConditionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(MemoryAdminService.class, () -> mock(MemoryAdminService.class))
            .withBean(MemoryDemoService.class, () -> mock(MemoryDemoService.class))
            .withUserConfiguration(MemoryAdminController.class);

    @Test
    void controllerIsAbsentByDefault() {
        runner.run(context ->
                assertThat(context).doesNotHaveBean(MemoryAdminController.class));
    }

    @Test
    void controllerIsRegisteredWhenEnabled() {
        runner.withPropertyValues("xtfcg.ai.memory.debug-api.enabled=true")
                .run(context ->
                        assertThat(context).hasSingleBean(MemoryAdminController.class));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

```bash
mvn -q -Dtest=MemoryAdminControllerTest,MemoryAdminControllerConditionTest test
```

Expected: 编译失败，`MemoryAdminController` 不存在。

- [ ] **Step 3: 实现 `MemoryAdminController`**

创建 `src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminController.java`：

```java
package com.xtfcg.orchestraresearch.memory.admin;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.*;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryMergeResult;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 记忆调试/演示 REST；仅 xtfcg.ai.memory.debug-api.enabled=true 时注册。
 */
@RestController
@RequestMapping("/api/memory")
@ConditionalOnProperty(prefix = "xtfcg.ai.memory.debug-api", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class MemoryAdminController {

    private final MemoryAdminService adminService;
    private final MemoryDemoService demoService;

    @GetMapping("/sessions/{conversationId}")
    public SessionState session(@PathVariable String conversationId) {
        return adminService.session(conversationId);
    }

    @GetMapping("/tasks/{taskId}")
    public MemoryAdminService.TaskDebugView task(@PathVariable String taskId) {
        return adminService.task(taskId);
    }

    @GetMapping("/tasks/{taskId}/partitions")
    public List<GroupPartition> partitions(@PathVariable String taskId) {
        return adminService.partitions(taskId);
    }

    @GetMapping("/long-term")
    public List<MemoryRecord> longTerm(
            @RequestParam(required = false) MemoryType type,
            @RequestParam(required = false) MemoryScope scope,
            @RequestParam(required = false) String ownerKey,
            @RequestParam(name = "key", required = false) String memoryKey,
            @RequestParam(name = "query", required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return adminService.queryLongTerm(MemoryQuery.builder()
                .type(type)
                .scope(scope)
                .ownerKey(ownerKey)
                .memoryKey(memoryKey)
                .keyword(keyword)
                .limit(Math.min(Math.max(limit, 1), 200))
                .offset(Math.max(offset, 0))
                .build());
    }

    @GetMapping("/long-term/{type}/{id}/audit")
    public List<AuditEntry> longTermAudit(@PathVariable MemoryType type, @PathVariable long id) {
        return adminService.longTermAudit(type, id);
    }

    @DeleteMapping("/long-term/{type}/{id}")
    public ResponseEntity<DeleteResult> deleteLongTerm(
            @PathVariable MemoryType type,
            @PathVariable long id,
            @RequestParam String reason,
            @RequestParam(defaultValue = "false") boolean purge,
            @RequestParam(defaultValue = "admin") String actor) {
        if (StrUtil.isBlank(reason)) {
            return ResponseEntity.badRequest().build();
        }
        var result = adminService.deleteLongTerm(type, id, actor, reason, purge);
        return result.getOutcome() == DeleteOutcome.NOT_FOUND
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(result)
                : ResponseEntity.ok(result);
    }

    @GetMapping("/preferences")
    public ResponseEntity<List<UserPreference>> preferences(
            @RequestParam(required = false) MemoryScope scope,
            @RequestParam String ownerKey) {
        if (StrUtil.isBlank(ownerKey)) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(adminService.queryPreferences(scope, ownerKey));
    }

    @DeleteMapping("/preferences/{id}")
    public ResponseEntity<DeleteResult> deletePreference(
            @PathVariable long id,
            @RequestParam String reason,
            @RequestParam(defaultValue = "false") boolean purge,
            @RequestParam(defaultValue = "admin") String actor) {
        if (StrUtil.isBlank(reason)) {
            return ResponseEntity.badRequest().build();
        }
        var result = adminService.deletePreference(id, actor, reason, purge);
        return result.getOutcome() == DeleteOutcome.NOT_FOUND
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(result)
                : ResponseEntity.ok(result);
    }

    @GetMapping("/preferences/{id}/audit")
    public List<AuditEntry> preferenceAudit(@PathVariable long id) {
        return adminService.preferenceAudit(id);
    }

    @PostMapping("/demo/merge")
    public WorkingMemoryMergeResult demoMerge(@RequestBody List<GroupPartition> partitions) {
        return demoService.merge(partitions);
    }

    @PostMapping("/demo/promotion")
    public PromotionResult demoPromotion(@RequestBody PromotionDemoRequest request) {
        return demoService.promote(request == null ? List.of() : request.candidates(),
                request == null ? null : request.session());
    }

    @PostMapping("/demo/conflict")
    public MemoryDemoService.ConflictDemoResult demoConflict(@RequestBody ConflictDemoRequest request) {
        return demoService.conflict(request == null ? null : request.current(),
                request == null ? null : request.candidate());
    }

    public record PromotionDemoRequest(List<MemoryCandidate> candidates, SessionState session) {
    }

    public record ConflictDemoRequest(MemoryRecord current, MemoryCandidate candidate) {
    }
}
```

- [ ] **Step 4: 配置开关**

在 `application.yaml` 的 `xtfcg.ai.memory` 下、`context` 块之后追加：

```yaml
      debug-api:
        enabled: false          # 记忆调试/演示 REST，默认关闭；仅本地排障时开启
```

- [ ] **Step 5: 运行测试确认通过**

```bash
mvn -q -Dtest=MemoryAdminControllerTest,MemoryAdminControllerConditionTest test
```

Expected: 8 个用例全部 PASS（6 个控制器用例 + 2 个开关用例）。

- [ ] **Step 6: 提交（先向用户确认）**

```bash
git add src/main/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminController.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminControllerTest.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/admin/MemoryAdminControllerConditionTest.java \
        src/main/resources/application.yaml
git commit -m "feat(memory): 新增默认关闭的调试演示 REST"
```

---

## Task 5: 偏好写入的 `userId` 归属

**Files:**
- Modify: `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryCandidate.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinator.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceService.java`
- Modify: `README.md`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermDtoJsonTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceServiceTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinatorTest.java`

**Interfaces:**
- Produces: `MemoryCandidate.userId`（服务端填充）
- Consumes: `MemorySession.userId`
- Behavior: GLOBAL 偏好写入归属 = `userId → default-owner → originConversationId`；`ownerKey` 不参与。

- [ ] **Step 1: 先改设计稿契约**

在 `2026-10-18-memory-architecture-design.md` §6.4 的 `MemoryCandidate` 代码块中，在 `originTaskId, originConversationId` 之后加一行：

```text
  userId?: string           // 服务端解析的偏好归属用户（GLOBAL 偏好写入口径）
```

在 §7.6 的契约列表末尾追加：

```markdown
实现约定（Stage 7）：`PreferenceService.apply` 的 GLOBAL 偏好归属优先取服务端填充的 `MemoryCandidate.userId`；为空时回退 `default-owner`，仍未配置回退 `originConversationId`。调用方自报的 `ownerKey` 不参与写入归属。
```

- [ ] **Step 2: 写失败测试**

在 `LongTermDtoJsonTest.candidateRoundTrip` 的 builder 中加 `.userId("user-1")`，并在断言中加：

```java
        assertThat(restored.getUserId()).isEqualTo("user-1");
```

在 `DefaultPreferenceServiceTest` 末尾追加：

```java
    @Test
    void applyResolvesGlobalOwnerByUserIdBeforeDefaults() {
        var candidate = candidate();
        candidate.setUserId("user-9");
        props.setDefaultOwner("single-user");
        when(store.findActive(MemoryScope.GLOBAL, "user-9", "report.language"))
                .thenReturn(Optional.empty());
        when(store.insertWithAudit(any(), any())).thenAnswer(invocation -> {
            UserPreference preference = invocation.getArgument(0);
            AuditEntry audit = invocation.getArgument(1);
            preference.setId(20L);
            audit.setAuditId(30L);
            return preference;
        });

        var result = service.apply(candidate, accepted());

        assertThat(result.getOutcome()).isEqualTo(WriteOutcome.INSERTED);
        verify(store).findActive(MemoryScope.GLOBAL, "user-9", "report.language");
        var preferenceCaptor = ArgumentCaptor.forClass(UserPreference.class);
        verify(store).insertWithAudit(preferenceCaptor.capture(), any());
        assertThat(preferenceCaptor.getValue().getOwnerKey()).isEqualTo("user-9");
    }
```

在 `DefaultTaskMemoryCoordinatorTest.taskFinishedWritesShortTermAndPromotesAccepted` 的 `MemorySession.builder()` 上补 `.userId("user-1")`，并把原来的：

```java
        verify(preferenceService).apply(eq(preference), any());
```

替换为：

```java
        var preferenceCaptor = ArgumentCaptor.forClass(MemoryCandidate.class);
        verify(preferenceService).apply(preferenceCaptor.capture(), any());
        assertThat(preferenceCaptor.getValue().getUserId()).isEqualTo("user-1");
```

- [ ] **Step 3: 运行测试确认失败**

```bash
mvn -q -Dtest=LongTermDtoJsonTest,DefaultPreferenceServiceTest,DefaultTaskMemoryCoordinatorTest test
```

Expected: 编译失败，`MemoryCandidate.userId` / `getUserId` 不存在。

- [ ] **Step 4: 实现字段与写入**

在 `MemoryCandidate` 的 `originConversationId` 之后加：

```java
    /** 服务端解析的归属用户；GLOBAL 偏好写入口径，调用方自报无效。 */
    private String userId;
```

在 `DefaultTaskMemoryCoordinator.promote` 中，把：

```java
                    if (decision.isAccepted()) {
                        if (candidate.getType() == MemoryType.PREFERENCE) {
                            preferenceService.apply(candidate, decision);
                        } else {
```

改为：

```java
                    if (decision.isAccepted()) {
                        if (candidate.getType() == MemoryType.PREFERENCE) {
                            candidate.setUserId(session.getUserId());
                            preferenceService.apply(candidate, decision);
                        } else {
```

在 `DefaultPreferenceService.resolveOwnerKey` 中，把：

```java
        var fallback = StrUtil.isNotBlank(props.getDefaultOwner())
                ? props.getDefaultOwner() : candidate.getOriginConversationId();
        return StrUtil.blankToDefault(fallback, "default-owner");
```

改为：

```java
        if (StrUtil.isNotBlank(candidate.getUserId())) {
            return candidate.getUserId();
        }
        var fallback = StrUtil.isNotBlank(props.getDefaultOwner())
                ? props.getDefaultOwner() : candidate.getOriginConversationId();
        return StrUtil.blankToDefault(fallback, "default-owner");
```

- [ ] **Step 5: 更新 README 的 userId 约束**

把 README「已知约束」中的：

```markdown
- **userId 可选**：入站消息可带 `{"userId":"user-1"}`（字母/数字/下划线/连字符、≤128）；非法或未传按无 userId 处理。GLOBAL 偏好**读取**优先 `userId`，否则 `default-owner`，未配置回退 `conversationId`；写入归属仍按 `default-owner` / `originConversationId`（Stage 7 切换 userId 写入）。
```

替换为：

```markdown
- **userId 可选**：入站消息可带 `{"userId":"user-1"}`（字母/数字/下划线/连字符、≤128）；非法或未传按无 userId 处理。GLOBAL 偏好的读取与写入归属都优先 `userId`，否则 `default-owner`，未配置回退 `conversationId`。
```

- [ ] **Step 6: 运行测试确认通过**

```bash
mvn -q -Dtest=LongTermDtoJsonTest,DefaultPreferenceServiceTest,DefaultTaskMemoryCoordinatorTest,DefaultMemoryCandidateExtractorTest,PromotionScenarioTest test
```

Expected: 全部 PASS。

- [ ] **Step 7: 提交（先向用户确认）**

```bash
git add docs/superpowers/specs/2026-10-18-memory-architecture-design.md \
        src/main/java/com/xtfcg/orchestraresearch/memory/api/MemoryCandidate.java \
        src/main/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinator.java \
        src/main/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceService.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/api/LongTermDtoJsonTest.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/longterm/DefaultPreferenceServiceTest.java \
        src/test/java/com/xtfcg/orchestraresearch/memory/lifecycle/DefaultTaskMemoryCoordinatorTest.java \
        README.md
git commit -m "feat(memory): 偏好写入按 userId 归属"
```

---

## Task 6: 旧类清理

**Files:**
- Delete: `src/main/java/com/xtfcg/orchestraresearch/memory/ConsolidatingChatMemory.java`
- Delete: `src/main/java/com/xtfcg/orchestraresearch/memory/RedisChatMemoryRepository.java`
- Delete: `src/main/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryService.java`
- Delete: `src/main/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryStore.java`
- Delete: `src/test/java/com/xtfcg/orchestraresearch/memory/ConsolidatingChatMemoryTest.java`
- Delete: `src/test/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryServiceTest.java`
- Delete: `src/test/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryStoreTest.java`
- Modify: `src/test/java/com/xtfcg/orchestraresearch/memory/MessageUtilTest.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/memory/MemorySummarizer.java`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepository.java`
- Modify: `src/main/resources/application.yaml`

**Interfaces:**
- Removes: `ConsolidatingChatMemory`、`RedisChatMemoryRepository`、`ResearchMemoryService`、`ResearchMemoryStore`
- Keeps: `research_memory` 表、`LongTermMemoryStore.migrateLegacyResearchMemory`、`TaskCheckpointStore`、`MessageUtil`

- [ ] **Step 1: 删除旧类与旧测试**

```bash
git rm src/main/java/com/xtfcg/orchestraresearch/memory/ConsolidatingChatMemory.java \
       src/main/java/com/xtfcg/orchestraresearch/memory/RedisChatMemoryRepository.java \
       src/main/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryService.java \
       src/main/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryStore.java \
       src/test/java/com/xtfcg/orchestraresearch/memory/ConsolidatingChatMemoryTest.java \
       src/test/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryServiceTest.java \
       src/test/java/com/xtfcg/orchestraresearch/memory/ResearchMemoryStoreTest.java
```

- [ ] **Step 2: 清理测试中的旧常量引用**

把 `MessageUtilTest.systemMessageMetadataSurvivesRoundTrip` 整体替换为：

```java
    @Test
    void systemMessageMetadataSurvivesRoundTrip() {
        // metadata 必须原样往返（旧 CHAT 摘要标记等场景依赖它）
        var original = SystemMessage.builder()
                .text("历史摘要正文")
                .metadata(Map.<String, Object>of("memory_summary", "true"))
                .build();

        var restored = MessageUtil.toMessage(MessageUtil.toJson(original));

        assertThat(restored.getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(restored.getText()).isEqualTo("历史摘要正文");
        assertThat(restored.getMetadata()).containsEntry("memory_summary", "true");
    }
```

- [ ] **Step 3: 清理主代码中的旧类注释**

`MemorySummarizer` 类注释改为：

```java
/**
 * 对话摘要器：把一段即将被短期记忆淘汰的旧对话压成一条摘要（供
 * 短期记忆窗口压缩使用）。
```

`PgVectorRepository` 中旧表注释改为：

```java
            // 旧长期研究记忆表：只读保留，供 memory_record 一次性迁移；新写入走 memory_record
```

- [ ] **Step 4: 清理旧配置**

在 `application.yaml` 的 `xtfcg.ai.memory.long-term` 块中删除：

```yaml
        top-k: 3                # 旧 ResearchMemoryService 使用；已无 Agent 调用，Stage 7 清理
```

并把：

```yaml
        min-score: 0.55         # 检索相似度下限，旧服务与新召回共用
```

改为：

```yaml
        min-score: 0.55         # 长期记忆召回相似度下限
```

- [ ] **Step 5: 验证没有残留引用**

```bash
grep -rn "ConsolidatingChatMemory\|RedisChatMemoryRepository\|ResearchMemoryService\|ResearchMemoryStore" src/main/java src/test/java
```

Expected: 无输出（`research_memory` 表名与 `TABLE_RESEARCH_MEMORY` 不算类引用）。

- [ ] **Step 6: 编译并运行受影响测试**

```bash
mvn -q -DskipTests compile
mvn -q -Dtest=MessageUtilTest,MemorySummarizerTest,LongTermMemoryStoreLegacyMigrationTest,DefaultTaskMemoryCoordinatorTest test
```

Expected: 编译成功；测试全部 PASS。

- [ ] **Step 7: 提交（先向用户确认）**

```bash
git add -A src/main/java/com/xtfcg/orchestraresearch/memory \
           src/test/java/com/xtfcg/orchestraresearch/memory \
           src/main/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepository.java \
           src/main/resources/application.yaml
git commit -m "refactor(memory): 删除旧记忆实现"
```

---

## Task 7: 文档收尾（STATUS / 设计稿 / README）

**Files:**
- Modify: `docs/superpowers/STATUS.md`
- Modify: `docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- Modify: `README.md`

**Interfaces:**
- No code changes.

- [ ] **Step 1: 更新 STATUS.md**

把 `docs/superpowers/STATUS.md` 整体替换为：

```markdown
# 记忆模块 v2 实施状态

- 更新时间：2026-11-02
- 设计稿：`docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- 计划目录：`docs/superpowers/plans/`

## 已完成

- [x] **Stage 1：`memory.api` 契约 / DTO + `LlmProvider` 接缝** —— 提交 `67c586b`；12 个定向用例
- [x] **Stage 2：工作记忆分区存储 + 确定性合并 + `ResumeView` + 实体** —— 提交 `ad288f4`；60 个定向用例
- [x] **Stage 3：短期记忆（`SessionState`、20 条原文窗口、滚动摘要并存、overflow 重试）** —— 提交 `6fc3b93`；30 个定向 + 2 个上下文回归
- [x] **Stage 4：晋升（候选提取、8 条准入规则含偏好、六类演示场景）** —— 提交 `9aca996`、`f9a7731`、`3d84ce0`、`ddfc01e`、`0efb9cb`；41 个定向 + 2 个上下文回归
- [x] **Stage 5：长期记忆（`memory_record` 单表、`user_preference` 非向量表、冲突裁决、审计、删除、召回、保留期清理）** —— 提交 `8aa10a3`…`db5828e`、`9caa271`，计划 `384387b`；89 个定向 + 2 个上下文回归
- [x] **Stage 6：上下文装配与 Agent 接线（固定段顺序、偏好固定注入、记忆栅栏每次重装配、Planner 工作记忆分区、done 守卫接线、旧键只读迁移）** —— 提交 `ca14d51`…`d60a733`，计划 `c52282d`；78 个定向/上下文回归 + 29 个存储回归
- [x] **Stage 7：调试 REST、演示接口与测试；旧类清理；偏好写入 `userId` 归属** —— 本次 Stage 7 系列提交（偏好查询、管理服务、演示服务、REST、清理、userId）；定向测试见验证基线

## 未完成

- [ ] **`docs/index.html` 分析页** —— 工作区未跟踪文件，待用户定夺是否入库（不属于记忆模块）。

## 下次入口

记忆模块 v2 已收尾；仅剩 `docs/index.html` 是否入库待用户定夺。

## 验证基线

```bash
# 编译
mvn -q -DskipTests compile

# Stage 7 定向（管理查询/演示/控制器/开关/偏好 userId/清理回归）
mvn -q -Dtest=PreferenceStoreTest,DefaultPreferenceServiceTest,MemoryAdminServiceTest,MemoryDemoServiceTest,MemoryAdminControllerTest,MemoryAdminControllerConditionTest,DefaultTaskMemoryCoordinatorTest,LongTermDtoJsonTest,MessageUtilTest,MemorySummarizerTest,LongTermMemoryStoreLegacyMigrationTest test

# Stage 6 定向 + 旧桥接 + 上下文回归（旧类删除后）
mvn -q -Dtest=ContextContractJsonTest,ContextPropertiesTest,DefaultContextAssemblerTest,MemoryContextRendererTest,LegacyCheckpointBridgeTest,LegacySessionMigratorTest,LongTermMemoryStoreLegacyMigrationTest,DefaultTaskMemoryCoordinatorTest,WSSessionMemoryIdentityTest,ReActBaseAgentMemoryTest,PlannerMemoryWiringTest,PlannerNodeTest,PlannerParallelExecutionTest,MigrationCheckTest test

# Stage 5 存储回归（29）
mvn -q -Dtest=LongTermMemoryStoreWriteTest,LongTermMemoryStoreReadTest,LongTermMemoryStoreCleanupTest,PreferenceStoreTest test
```
```

- [ ] **Step 2: 更新设计稿实施状态**

把 `2026-10-18-memory-architecture-design.md` §14 的两处改为：

```markdown
实施状态（2026-11-02）：第 1-7 项已完成并提交；进度与提交号见 `docs/superpowers/STATUS.md`。
```

```markdown
- [x] 7. 调试 REST、演示接口与测试；旧类清理与偏好写入 `userId` 归属。
```

在 §11 的契约列表末尾追加：

```markdown
实现约定（Stage 7）：控制器为 `memory.admin.MemoryAdminController`，仅 `xtfcg.ai.memory.debug-api.enabled=true` 时注册；查询/删除走各层服务，演示接口只调用 `WorkingMemoryMerger` / `AdmissionService` / `SemanticConflictResolver`，不写库、不调用 LLM；冲突演示返回的审计条目 `persisted=false`，仅供演示。
```

- [ ] **Step 3: 更新 README**

把「测试」注释中的 `Stage 1-6` 改为 `Stage 1-7`：

```bash
mvn test   # 各阶段定向测试；记忆模块 Stage 1-7 见 docs/superpowers/plans/
```

在「记忆模块（三层）」段落末尾、`## 已知约束` 之前插入：

```markdown
**调试/演示 REST**（`xtfcg.ai.memory.debug-api.enabled=true`，默认关闭）：`/api/memory/sessions`、`/tasks`、`/long-term`、`/preferences` 提供会话/任务/分区/长期记忆/偏好的查询、审计与删除；`/api/memory/demo/{merge,promotion,conflict}` 为纯内存、确定性演示，不写库、不调用 LLM。
```

- [ ] **Step 4: 提交（先向用户确认）**

```bash
git add docs/superpowers/STATUS.md \
        docs/superpowers/specs/2026-10-18-memory-architecture-design.md \
        README.md
git commit -m "docs(memory): 同步第七阶段收尾"
```

---

## 验收对照

| 需求 | 承接 Task | 验收方式 |
|---|---|---|
| `GET /api/memory/sessions/{conversationId}` | Task 2/4 | `MemoryAdminServiceTest`、`MemoryAdminControllerTest` |
| `GET /api/memory/tasks/{taskId}`（TaskState + ResumeView） | Task 2/4 | `taskReturnsMergedStateResumeViewAndOmittedPartitions` |
| `GET /api/memory/tasks/{taskId}/partitions` | Task 2/4 | `sessionAndPartitionsDelegate` |
| `GET /api/memory/long-term`（type/scope/key/query） | Task 2/4 | `longTermQueryMapsAliasesAndClampsLimit` |
| `GET /api/memory/long-term/{type}/{id}/audit` | Task 2/4 | `longTermOperationsDelegate` |
| `DELETE /api/memory/long-term/{type}/{id}`（reason 必填、purge） | Task 4 | `deleteLongTermRequiresReason`、`deleteLongTermNotFoundReturns404` |
| `GET /api/memory/preferences?ownerKey=&scope=` | Task 1/2/4 | `PreferenceStoreTest`、`queryDelegatesUnlessDisabled`、`preferencesRequireOwnerKey` |
| `DELETE /api/memory/preferences/{id}`、审计 | Task 1/2/4 | `preferenceOperationsDelegate` |
| `POST /api/memory/demo/merge` | Task 3/4 | `mergeUsesDeterministicMerger`、`demosDelegate` |
| `POST /api/memory/demo/promotion` | Task 3/4 | `promotionEvaluatesEveryCandidateAndSkipsNulls` |
| `POST /api/memory/demo/conflict` | Task 3/4 | 三个 `conflict...` 用例 |
| 调试接口默认关闭 | Task 4 | `MemoryAdminControllerConditionTest` |
| 演示不依赖 LLM/DB | Task 3 | `MemoryDemoService` 只注入 `WorkingMemoryMerger` 与 `AdmissionService` |
| 旧类清理 | Task 6 | `grep` 无引用 + 编译 |
| 偏好写入 `userId` 归属 | Task 5 | `applyResolvesGlobalOwnerByUserIdBeforeDefaults`、`taskFinishedWritesShortTermAndPromotesAccepted` |
| 文档同步 | Task 7 | STATUS / 设计稿 / README 更新 |

## 最终验证命令

```bash
mvn -q -DskipTests compile
mvn -q -Dtest=PreferenceStoreTest,DefaultPreferenceServiceTest,MemoryAdminServiceTest,MemoryDemoServiceTest,MemoryAdminControllerTest,MemoryAdminControllerConditionTest,DefaultTaskMemoryCoordinatorTest,LongTermDtoJsonTest,MessageUtilTest,MemorySummarizerTest,LongTermMemoryStoreLegacyMigrationTest test
```

Expected: 编译成功；全部定向测试 PASS。
