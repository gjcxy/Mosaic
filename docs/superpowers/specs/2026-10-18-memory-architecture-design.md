# 记忆模块三层架构设计

- 日期：2026-10-18
- 状态：设计稿（已确认方向，待拆实施计划）
- 范围：工作记忆 / 短期记忆 / 长期记忆的架构框架与模块间契约
- 非范围：摘要算法、具体 SQL DDL、缓存实现、代码级实现顺序

> 本文只固定分层、职责、接口、数据契约、生命周期与验收边界。接口签名和数据形状是契约；内部算法与存储实现可以替换，但不得改变契约语义。

---

## 1. 背景与目标

现有记忆模块由三块拼成：

- `ConsolidatingChatMemory`：按 token 预算压缩的会话消息列表；
- `TaskCheckpointStore`：每会话单槽的任务断点；
- `ResearchMemoryService`：单张 `research_memory` 向量表的研究结论沉淀。

它解决了“多轮对话能记住上一轮”和“历史结论能检索”，但还不是一套完整的三层记忆系统：工作记忆没有结构化任务状态，短期记忆本质上是聊天记录仓库，长期记忆只有单一向量表，缺少准入、冲突裁决、删除与审计。

本设计要达成：

1. 明确区分“上下文窗口”和“记忆系统”。
2. 工作记忆以结构化任务状态为主，具备真实压缩策略，可序列化、可恢复。
3. 短期记忆按 session / task 隔离，有明确 TTL 与清理策略，只存结构化状态。
4. 任务结束时演示一次完整晋升：只有有证据的高价值信息进入长期层。
5. 长期层内部区分语义记忆与情景记忆。
6. 模型不能直接写长期记忆：模型只产候选 + 置信度 + 依据，规则层裁决。
7. 同一键的新旧值按“来源可信度 + 时间新旧”裁决，并保留变更历史。
8. 长期记忆可删除、可审计，并提供调试 REST 与单测作为演示入口。

---

## 2. 设计原则

1. **上下文窗口不是记忆层。** 上下文窗口是每次 LLM 调用前的临时投影，有 token 预算、不持久化；记忆系统才是持久层。
2. **Agent 不直接碰存储。** Agent 只依赖 `memory.api`；Redis、PostgreSQL、向量库都藏在存储适配器后面。
3. **结构化状态优先。** 能进 schema 的信息进 schema；自然语言摘要只作辅助，不作为恢复与审计的依据。
4. **压缩不是截断。** 任何超预算都通过“摘要、关键信息抽取、转 artifact 引用”之一处理。
5. **写长期记忆必须过准入。** 模型没有长期记忆写端口；候选与裁决分离。
6. **裁决确定、可回放。** 晋升、冲突、删除都留下规则结果与审计记录，演示可重复。
7. **记忆故障不阻断主任务。** 读失败降级为空，写失败记录并继续；长期写入原子化，不留半条记录。

---

## 3. 总体架构

```text
┌──────────────────────────────────────────────────────────────┐
│ Agent 层：Planner / Researcher / Analyst / Writer / Reviewer │
│ 只依赖 memory.api，不直接碰 Redis、PG、向量库                 │
└──────────────────────────┬───────────────────────────────────┘
                           │
┌──────────────────────────▼───────────────────────────────────┐
│ memory.api                                                   │
│  TaskMemoryCoordinator（生命周期入口）                        │
│  ContextAssembler（读侧上下文窗口装配）                       │
│  DTO / 枚举 / 异常契约                                        │
└───────┬───────────────┬───────────────┬──────────────────────┘
        │               │               │
┌───────▼───────┐ ┌─────▼─────────┐ ┌───▼──────────────────────┐
│ Working       │ │ Short-Term    │ │ Promotion                │
│ Memory        │ │ Memory        │ │ 候选提取 + 准入裁决       │
│ 任务级结构化态 │ │ 会话级结构化态 │ │ 无独立存储                │
└───────┬───────┘ └─────┬─────────┘ └───┬──────────────────────┘
        │               │               │
   Redis MEM:WORKING  Redis MEM:SESSION  │
        │               │               ▼
        │               │      ┌──────────────────────────────┐
        │               │      │ Long-Term Memory             │
        │               │      │  Semantic / Episodic / Audit │
        │               │      └──────────────┬───────────────┘
        │               │                     │
        │               │                PostgreSQL
        └───────────────┴─────────────────────┘
                    读侧统一由 ContextAssembler 消费
```

分层说明：

| 层 | 生命周期 | 存什么 | 不存什么 |
|---|---|---|---|
| 上下文窗口 | 单次 LLM 调用 | 从三层记忆投影出的有界区块 | 不持久化、不参与写入 |
| 工作记忆 | 单个 task，任务结束后可保留快照 | 目标、约束、计划、工具结果引用、待办、事实 | 不存原始长文本与完整工具输出 |
| 短期记忆 | 会话（可跨 task） | 会话摘要、任务引用、临时约束 | 不存原始聊天消息列表 |
| 长期记忆 | 跨会话 | 语义记忆、情景记忆、审计 | 不存无证据的模型猜测与一次性要求 |

---

## 4. 身份与生命周期

### 4.1 标识

| 标识 | 来源 | 作用域 | 契约 |
|---|---|---|---|
| `conversationId` | 客户端（沿用现有契约） | 会话 / 短期记忆 | 跨连接复用；缺失或非法时回退到本次连接 ID |
| `taskId` | 服务端每轮生成 | 工作记忆 / 任务隔离 | 不透明字符串；任务开始前生成；全链路传递 |
| `stepId` | 服务端 | 工作记忆内步骤 | 每次子任务或工具调用一个 |
| `scope` | 晋升时裁决 | 长期记忆可见范围 | `CONVERSATION / PROJECT / GLOBAL` |

同一 `conversationId` 同时只允许一个运行中任务（沿用现有并发守卫）。不同 task 的工作记忆互不覆盖。

### 4.2 生命周期

```text
用户消息
  → 服务端生成 taskId
  → TaskMemoryCoordinator.begin(conversationId, userText)
  → 加载 SessionState
  → 尝试恢复未完成 TaskSnapshot
  → ContextAssembler.assemble(...) 得到 ContextBundle
  → Agent ReAct 循环
  → 每个子任务结束：TaskMemoryCoordinator.onStepCompleted(taskId, StatePatch)
  → 任务正常结束：onTaskFinished(taskId, TaskOutcome)
  → 任务取消/失败：onTaskCancelled(taskId, reason)
```

契约：

- `onTaskFinished` / `onTaskCancelled` 对同一 `taskId` 幂等；重复调用不得产生第二次晋升或第二条终态审计。
- 任务正常结束才允许晋升；取消、失败、超时只保留可恢复快照与任务引用。
- 任务开始时的恢复是“注入可恢复视图，由模型按用户语义决定是否接续”，不在代码里强制续跑。

---

## 5. 模块职责与依赖规则

| 模块 | 职责 | 对外契约 | 依赖 |
|---|---|---|---|
| `memory.api` | Agent 唯一可见面 | `TaskMemoryCoordinator`、`ContextAssembler`、DTO | 无 |
| `memory.working` | 任务级实时状态、快照、恢复 | `WorkingMemoryService` | Redis、api DTO |
| `memory.shortterm` | 会话级状态、滚动摘要、TTL | `SessionMemoryService` | Redis、摘要端口 |
| `memory.promotion` | 任务结束后的候选提取与准入裁决 | `MemoryCandidateExtractor`、`AdmissionService` | working 读端口、longterm 写端口 |
| `memory.longterm` | 语义/情景记忆、冲突裁决、审计、删除 | `LongTermMemoryService` | PostgreSQL、嵌入端口 |
| `memory.context` | 只读装配上下文窗口 | `ContextAssembler` | 三层读端口 |
| `memory.admin` | 调试/审计 REST | Admin API | 各层读/删除端口 |
| `memory.storage` | Redis/PG 适配器 | 实现各 Store 接口 | 基础设施 |
| `memory.config` | 配置绑定 | `MemoryProperties` | 无 |

依赖方向固定：

```text
agent → memory.api → working / shortterm / promotion / longterm / context
promotion → longterm.api（只经准入后的写端口）
context → working.read / shortterm.read / longterm.read
admin → 各层 read/delete
```

禁止反向依赖；禁止 Agent 直接 import `memory.longterm` 或 `memory.storage`。

---

## 6. 数据契约

### 6.1 工作记忆

#### TaskState

```text
TaskState {
  schemaVersion: string
  identity: { conversationId, taskId }
  goal: string
  constraints: Constraint[]
  plan: PlanItem[]
  toolResults: ToolResultRef[]
  todos: Todo[]
  facts: Fact[]
  openQuestions: string[]
  rollingSummary: string
  status: RUNNING | SUCCEEDED | FAILED | CANCELLED
  step: int
  version: long
  createdAt, updatedAt: timestamp
}

Constraint { id, text, source, evidenceRefs[], temporary: bool }
PlanItem   { id, agent, description, status, dependsOn[], resultRef }
ToolResultRef { stepId, tool, status, summary, artifactRef, observedAt }
Todo       { id, text, status }
Fact       { key?, text, evidenceRefs[], confidence, source }
```

契约：

- `goal / constraints / plan / toolResults / todos` 是必选压缩载体；原始工具输出不整段进入状态，只保留摘要 + `artifactRef`。
- `facts` 必须带 `evidenceRefs`；没有证据的模型猜测不得进入。
- 集合必须有上限；溢出时只能“摘要 / 抽取 / 转 artifact 引用”，不允许简单截断。
- `schemaVersion` 随快照持久化；读取方遇到不兼容版本必须降级，不得崩溃。

#### StatePatch

```text
StatePatch {
  patchId: string
  expectedVersion: long
  goal?: string
  constraintsAdd?: Constraint[]
  constraintsRemove?: string[]
  planUpsert?: PlanItem[]
  toolResultsAdd?: ToolResultRef[]
  todosReplace?: Todo[]
  factsAdd?: Fact[]
  openQuestionsAdd?: string[]
  resolveQuestions?: string[]
  rollingSummary?: string
}
```

契约：

- `patchId` 是幂等键；同一 `patchId` 重复提交不得重复追加。
- `expectedVersion` 不匹配时返回 `ConcurrentUpdate`，不得静默覆盖。
- Patch 只做增量合并；全量替换只允许 `todosReplace` 与 `rollingSummary`。

#### TaskSnapshot / ResumeView

```text
TaskSnapshot {
  schemaVersion: string
  state: TaskState
  resumeView: {
    targetTask: string
    subTaskChain: SubTaskSnapshot[]
    executedIndex: int
    finished: bool
    updatedAt: timestamp
  }
}

SubTaskSnapshot { agent, subTask, maxStep, result }
```

契约：

- `TaskSnapshot` 是 `TaskState` 的可序列化快照；序列化/反序列化必须往返一致。
- `ResumeView` 承接现有 `TaskCheckpoint` 的续跑语义，字段含义不变。
- 快照写入失败不阻断任务，但必须记录降级日志。

### 6.2 短期记忆

```text
SessionState {
  schemaVersion: string
  conversationId: string
  rollingSummary: string
  lastTaskId?: string
  unfinishedTaskId?: string
  taskRefs: TaskRef[]
  activeConstraints: Constraint[]
  updatedAt, expiresAt: timestamp
}

TaskRef { taskId, goal, status, summary, artifactRefs[], endedAt }
```

契约：

- **不存原始消息列表。** 短期记忆是结构化任务状态，不是聊天记录仓库。
- `taskRefs` 是任务索引，最多 N 条，FIFO 淘汰；任务详情由工作记忆快照承载。
- `activeConstraints` 保存本会话有效的一次性/临时约束，不自动晋升。
- 滚动摘要只作辅助上下文，不替代结构化状态，也不作为恢复依据。

### 6.3 晋升候选

```text
MemoryCandidate {
  candidateId: string
  type: SEMANTIC | EPISODIC
  scope: CONVERSATION | PROJECT | GLOBAL
  memoryKey?: string
  value: string
  summary?: string
  confidence: double
  source: USER_EXPLICIT | VERIFIED_TOOL | REPORT_ARTIFACT | MODEL_INFERENCE | CHITCHAT
  evidence: EvidenceRef[]
  temporary: bool
  observedAt: timestamp
  originTaskId, originConversationId
}

EvidenceRef {
  kind: MESSAGE | TOOL_RESULT | ARTIFACT | REPORT
  ref: string
  quote?: string
  observedAt: timestamp
}
```

契约：

- 语义记忆必须提供 `memoryKey`；情景记忆以 `originTaskId` 定位，`memoryKey` 可为空。
- `evidence` 不得为空；没有证据的候选只能进入审计，不能进入长期记忆。
- `confidence` 是模型给出的置信度，不是最终裁决结果。
- **模型不能直接写长期记忆。** 模型只能输出候选；写入必须经过 `AdmissionService`。

### 6.4 准入结果

```text
AdmissionDecision {
  candidateId: string
  accepted: bool
  outcome: ACCEPT | REJECT
  ruleResults: RuleResult[]
  reason: string
  decidedAt: timestamp
}

RuleResult { ruleId, passed, reason }
```

默认规则契约（阈值可配置，顺序固定）：

| 规则 | 行为 |
|---|---|
| `EVIDENCE_REQUIRED` | 无证据直接拒绝；语义记忆必须有明确证据引用 |
| `SOURCE_TRUST` | `USER_EXPLICIT > VERIFIED_TOOL > REPORT_ARTIFACT > MODEL_INFERENCE > CHITCHAT`；`MODEL_INFERENCE` 与 `CHITCHAT` 默认拒绝，除非用户后续明确确认并把来源改为 `USER_EXPLICIT` |
| `CONFIDENCE_THRESHOLD` | 语义记忆默认 ≥ 0.8，情景记忆默认 ≥ 0.6 |
| `NOT_TEMPORARY` | `temporary=true` 或一次性要求不晋升 |
| `NO_CHITCHAT` | 寒暄、无信息量内容不晋升 |
| `KEY_REQUIRED` | 语义记忆无 `memoryKey` 拒绝；情景记忆必须有 `originTaskId` |
| `SCOPE_ALLOWED` | 只有满足证据等级才允许提升到 `PROJECT/GLOBAL` |

被拒绝的候选写入审计（动作 `REJECT`），但不进入长期记忆检索。

### 6.5 长期记忆记录与审计

```text
SemanticMemory {
  id, scope, memoryKey, value, confidence, source,
  evidence[], version, status, validFrom, updatedAt, deletedAt?
}

EpisodicMemory {
  id, taskId, conversationId, scope, goal, summary, outcome,
  artifactRefs[], confidence, source, evidence[],
  createdAt, expiresAt?, status
}

AuditEntry {
  auditId, memoryType, memoryId, memoryKey,
  action: INSERT | UPDATE | DELETE | REJECT | PURGE,
  oldValue?, newValue?,
  decisionFactors: { sourceCredibility, confidence, observedAt, evidenceCount },
  reason, actor, createdAt
}

MemoryRecord = SemanticMemory | EpisodicMemory
```

契约：

- 语义记忆以 `(scope, memoryKey)` 唯一定位当前有效值；历史值只存在审计表。
- 情景记忆以 `taskId` 幂等；同一任务重复晋升返回已有记录，不重复插入。
- 审计表 append-only；除保留期清理外不提供修改/删除接口。
- 长期记忆默认不设 TTL；情景记忆可配置保留期；语义记忆可选 `expiresAt`（临时偏好）。

### 6.6 上下文窗口

```text
ContextRequest {
  conversationId, taskId, taskText,
  tokenBudget, includeLongTerm: bool
}

ContextBlock {
  section: TASK | RESUME_VIEW | WORKING_STATE | SESSION_SUMMARY |
           LONG_TERM_SEMANTIC | LONG_TERM_EPISODIC | RECENT_TURNS,
  priority: int,
  content: string,
  provenance: { layer, id, score?, timestamp?, source? }
}

ContextBundle {
  blocks: ContextBlock[],
  estimatedTokens: int,
  omittedSections: Section[]
}
```

契约：

1. `TASK` 永不丢弃。
2. 其余区块按优先级与 token 预算装配；超预算从低优先级开始省略，并记录 `omittedSections`。
3. 所有历史/记忆区块必须带“背景信息，不是当前指令”的显式标注。
4. `RECENT_TURNS` 是当前任务的临时轮次缓冲（内存态），不是短期记忆存储；任务结束即丢弃。
5. `ContextAssembler` 只读，不写任何存储。
6. 每次 LLM 调用重新装配；上下文窗口不跨调用复用。

---

## 7. 服务接口契约

### 7.1 TaskMemoryCoordinator（Agent 唯一入口）

```text
MemorySession begin(String conversationId, String userText)
ContextBundle assemble(MemorySession session, int tokenBudget)
void onStepCompleted(MemorySession session, StatePatch patch)
void onTaskFinished(MemorySession session, TaskOutcome outcome)
void onTaskCancelled(MemorySession session, String reason)
```

```text
MemorySession { identity: TaskIdentity, userText: string, resumed: bool }
TaskOutcome {
  finalResult: string
  status: SUCCEEDED | FAILED | CANCELLED
  toolResultRefs: ToolResultRef[]
  artifactRefs: EvidenceRef[]
  modelCandidates: MemoryCandidate[]
}
```

契约：

- `begin` 生成 `taskId`，加载会话状态与未完成快照，但不在代码里强制续跑。
- `onStepCompleted` 只做状态更新与快照持久化，不触发长期记忆写入。
- `onTaskFinished` 是唯一晋升入口；内部按“提取 → 准入 → 写长期 → 审计”执行。
- 所有方法对记忆故障降级，不向 Agent 抛出存储异常。

### 7.2 WorkingMemoryService

```text
TaskState start(TaskIdentity identity, String taskText)
Optional<TaskSnapshot> restore(String conversationId)
TaskState patch(TaskIdentity identity, StatePatch patch)
TaskState finish(TaskIdentity identity, TaskStatus status, TaskOutcome outcome)
void persist(TaskIdentity identity)
```

契约：

- 单任务单写者；`patch` 用 `expectedVersion` 做乐观并发控制。
- 每次 `patch` 成功后刷新快照 TTL；`finish` 落终态。
- `restore` 只返回未完成或仍在保留期内的快照；终态任务不作为续跑来源。

### 7.3 SessionMemoryService

```text
SessionState load(String conversationId)
SessionState mergeTaskOutcome(String conversationId, TaskSummary summary)
void clear(String conversationId)
CleanupReport cleanup()
```

```text
TaskSummary { taskId, goal, status, summary, artifactRefs[], endedAt }
CleanupReport { removedSessions, removedTasks, removedEpisodic, removedSoftDeleted }
```

契约：

- 写入刷新滑动 TTL；`taskRefs` 按 FIFO 裁剪到上限。
- `mergeTaskOutcome` 幂等：同一 `taskId` 重复合并不产生重复 `TaskRef`。
- `cleanup` 幂等；Redis TTL 是第一道防线，`cleanup` 负责索引、过期情景记忆与软删除记录。

### 7.4 Promotion

```text
List<MemoryCandidate> extract(TaskOutcome outcome, SessionState session)
AdmissionDecision evaluate(MemoryCandidate candidate, SessionState session)
```

契约：

- `extract` 同时接收规则提取结果与模型候选；模型候选必须携带 `evidence` 与 `confidence`。
- `evaluate` 是纯规则裁决，不调用 LLM，保证演示确定性。
- 裁决结果必须包含逐条 `RuleResult`，便于审计与调试。

### 7.5 LongTermMemoryService

```text
RecallResult recall(RecallQuery query)
WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision)
Optional<MemoryRecord> get(MemoryType type, long id)
List<MemoryRecord> query(MemoryQuery query)
List<AuditEntry> audit(MemoryType type, long id)
DeleteResult delete(MemoryType type, long id, String actor, String reason, boolean purge)
```

```text
RecallQuery { query, conversationId, types[], topK, minScore, maxChars }
RecallHit { type, id, memoryKey, value, score, confidence, source, updatedAt, evidence[] }
RecallResult { hits[], omitted, degraded }
WriteResult { outcome: INSERTED | UPDATED | DUPLICATE | REJECTED_CONFLICT |
                        REJECTED_POLICY | FAILED,
              memoryId?, version?, auditId?, reason? }
DeleteResult { outcome: SOFT_DELETED | PURGED | NOT_FOUND, auditId? }
```

契约：

- `apply` 只接受 `accepted=true` 的准入结果；未准入候选不得调用。
- 当前值更新与审计写入在同一事务内；失败返回 `FAILED`，不留半条记录。
- 语义冲突按第 8.5 节裁决；情景记忆按 `taskId` 幂等。
- `recall` 合并语义与情景命中，返回来源与分数；排序至少考虑相似度、置信度与时效，`scope` 先过滤再参与加权；超 `maxChars` 时按契约裁剪并标记 `omitted`。
- 库不可用时 `recall` 返回 `degraded=true` 的空结果；`apply` 返回 `FAILED`。

### 7.6 ContextAssembler

```text
ContextBundle assemble(ContextRequest request)
```

契约：

- 只调用三层读端口，不写任何存储。
- 区块顺序固定：`TASK → RESUME_VIEW → WORKING_STATE → SESSION_SUMMARY → LONG_TERM_SEMANTIC → LONG_TERM_EPISODIC → RECENT_TURNS`。
- 每个区块带 `provenance`，便于日志与调试。
- `TASK` 永不省略；其余按优先级与预算裁剪，记录 `omittedSections`。

---

## 8. 关键行为契约

### 8.1 上下文窗口与记忆系统

- 上下文窗口 = `ContextBundle`，每次 LLM 调用临时生成，有 token 预算，不持久化。
- 记忆系统 = `TaskState` / `SessionState` / 长期记录，有 schema、TTL、审计。
- 上下文窗口省略某个区块，不影响记忆系统中的持久状态；下一次调用可重新装配。

### 8.2 压缩

工作记忆采用**结构化状态为主 + 滚动摘要为辅**：

- 主压缩：目标/约束/计划/工具结果/待办/事实进入 `TaskState`；原始长输出转 `summary + artifactRef`。
- 辅助压缩：对话类上下文超预算时生成滚动摘要；摘要失败保留原状态，不丢结构化字段。
- 任何溢出都必须经过“摘要、关键信息抽取、转引用”之一，**禁止仅靠截断**。
- 压缩结果必须可序列化；恢复以结构化状态为准，摘要只补背景。

### 8.3 晋升

只在任务正常结束（`status=SUCCEEDED`）时触发；`FAILED` / `CANCELLED` 不晋升：

```text
TaskOutcome
  → MemoryCandidateExtractor.extract()
      ├─ 规则提取：用户明确陈述、已验证工具结果、报告产物
      └─ 模型候选：candidate + confidence + evidence
  → AdmissionService.evaluate() 逐条裁决
  → LongTermMemoryService.apply() 仅接收 accepted 候选
  → 审计记录：ACCEPT / REJECT 全部留痕
```

演示必须覆盖五类输入：

| 输入 | 期望 |
|---|---|
| 用户明确偏好（如“以后报告都用中文”） | 接受，写入语义记忆 |
| 工具验证过的事实 | 接受，写入语义或情景记忆 |
| 寒暄（“你好”） | 拒绝 |
| 模型猜测（无证据） | 拒绝 |
| 一次性临时要求（“这次先给我 3 条”） | 拒绝晋升，仅留在会话状态 |

### 8.4 准入规则

- 规则层是确定性的；模型只提供候选、置信度、依据。
- 证据缺失、来源不可信、置信度不足、临时要求、寒暄，均拒绝。
- 拒绝的候选写审计，方便演示与排障；不得进入长期检索。
- 规则阈值可配置，但规则顺序与语义不可被配置绕过。

### 8.5 冲突裁决

同一 `(scope, memoryKey)` 出现新候选时：

1. 无当前值 → `INSERT`。
2. 有当前值 → 比较来源可信度，高者胜。
3. 可信度相同 → 比较 `observedAt`，新者胜。
4. 仍相同 → 保留当前值（确定性 tie-break）。
5. 败者返回 `REJECTED_CONFLICT`，写审计，当前值不变。
6. 胜者更新当前值、`version + 1`，旧值写入审计（动作 `UPDATE`）。

演示至少覆盖：

- 低可信度新值被拒；
- 同可信度新值按时间胜出；
- 冲突历史可通过审计接口完整回放。

### 8.6 删除与审计

- 默认软删除：`status=DELETED`、`deletedAt` 置位；检索排除，审计保留。
- 管理端显式 `purge=true` 才允许物理删除；物理删除也写 `PURGE` 审计。
- 审计查询按 `(memoryType, memoryId)` 返回完整变更链。
- 审计表 append-only；保留期清理也必须留下清理记录。

### 8.7 失败与降级

- 读失败：返回空上下文，任务继续，记录降级日志。
- 工作记忆写失败：任务继续；快照可能丢失，任务结束仍可晋升。
- 晋升/准入失败：不影响最终结果；候选与裁决写入审计或告警日志。
- 长期写入：当前值与审计同事务；失败返回 `FAILED`，不产生半条记录。
- 并发：同一会话单任务；语义键冲突由唯一约束 + 版本检查兜底，冲突返回 `CONCURRENT_UPDATE`，调用方重试一次或拒绝。
- 反序列化失败/版本不兼容：工作/短期降级为“无记忆”，长期跳过该条并告警。

---

## 9. 存储契约

| 层 | 存储 | 键/表 | 生命周期 |
|---|---|---|---|
| 工作记忆 | Redis | `MEM:WORKING:{taskId}` | 24h，patch 刷新 |
| 短期记忆 | Redis | `MEM:SESSION:{conversationId}` | 滑动 7d |
| 语义记忆 | PostgreSQL | `memory_semantic` | 默认永久，可设 `expires_at` |
| 情景记忆 | PostgreSQL | `memory_episodic` | 可配置保留期 |
| 审计 | PostgreSQL | `memory_audit` | append-only，按保留期清理 |
| 上下文窗口 | 无 | 内存 `ContextBundle` | 单次调用 |

表契约（最小字段集，DDL 由实现决定）：

- `memory_semantic`：`id, scope, memory_key, value, confidence, source, evidence, version, status, valid_from, updated_at, deleted_at, embedding`；唯一约束保证同一 `(scope, memory_key)` 只有一条 `ACTIVE`。
- `memory_episodic`：`id, task_id, conversation_id, scope, goal, summary, outcome, artifact_refs, confidence, source, evidence, created_at, expires_at, status, embedding`；`task_id` 幂等。
- `memory_audit`：`id, memory_type, memory_id, memory_key, action, old_value, new_value, decision_factors, reason, actor, created_at`；`memory_id` 在拒绝候选的 `REJECT` 记录中可为空。

Redis 键契约：

- `MEM:WORKING:{taskId}`：`TaskSnapshot` JSON，TTL 由 `working.ttl-hours` 控制。
- `MEM:SESSION:{conversationId}`：`SessionState` JSON，滑动 TTL 由 `session.ttl-hours` 控制。
- 旧 `CHAT:*` 不再作为新架构的短期记忆；旧 `CHECKPOINT:*` 只保留一个版本的只读兼容。

---

## 10. 与现有实现的迁移边界

| 现有 | 新归属 |
|---|---|
| `ReActBaseAgent.injectDialogueHistory / injectLongTermMemory / saveDialogue` | 收敛到 `TaskMemoryCoordinator` + `ContextAssembler`；Agent 不再直接读写记忆 |
| `ConsolidatingChatMemory` | 降为短期层内部的滚动摘要适配器，不再作为 Agent 可见的 `ChatMemory` |
| `TaskCheckpoint / TaskCheckpointStore` | 并入 `TaskSnapshot.ResumeView`，续跑语义不变 |
| `ResearchMemoryService / ResearchMemoryStore` | 拆为语义/情景两个读写端口 + 审计仓储 |
| `MemorySummarizer` | 保留为摘要端口实现，不对外暴露 |

迁移契约：

- 旧 `research_memory` 数据一次性迁入 `memory_episodic`，以自然键幂等。
- 旧 `CHECKPOINT:{conversationId}` 保留一个版本的只读兼容；新写入统一走 `MEM:WORKING`。
- 旧 `CHAT:*` 消息列表不迁移为长期记忆，也不作为短期记忆；跨轮语境由新的 `SessionState` 滚动摘要与任务引用承担。
- 迁移失败不阻断启动；记忆降级为“无历史”，记录告警。

---

## 11. 管理/演示 REST

仅在 `xtfcg.ai.memory.debug-api.enabled=true` 时注册：

| 方法/路径 | 用途 |
|---|---|
| `GET /api/memory/sessions/{conversationId}` | 查看短期会话状态与任务引用 |
| `GET /api/memory/tasks/{taskId}` | 查看工作记忆快照/恢复视图 |
| `GET /api/memory/long-term?type=&scope=&key=&query=` | 查询语义/情景记忆 |
| `GET /api/memory/long-term/{type}/{id}/audit` | 查看变更历史 |
| `DELETE /api/memory/long-term/{type}/{id}` | 软删除；`purge=true` 物理删除 |
| `POST /api/memory/demo/promotion` | 输入一组候选，返回逐条准入决定 |
| `POST /api/memory/demo/conflict` | 输入同键新旧值，返回裁决与审计链 |

契约：

- 调试接口默认关闭；生产环境不注册。
- 演示接口不依赖真实 LLM 调用，直接接收候选，保证可重复。
- 删除接口必须带 `reason`，并写入审计。

---

## 12. 配置契约

| 配置 | 默认值 | 说明 |
|---|---|---|
| `xtfcg.ai.memory.working.ttl-hours` | 24 | 工作记忆快照 TTL |
| `xtfcg.ai.memory.working.max-tool-results` | 20 | 单任务保留的工具结果引用上限 |
| `xtfcg.ai.memory.session.ttl-hours` | 168 | 会话状态滑动 TTL |
| `xtfcg.ai.memory.session.max-task-refs` | 10 | 会话内任务引用上限 |
| `xtfcg.ai.memory.session.summary-max-chars` | 2000 | 会话滚动摘要上限 |
| `xtfcg.ai.memory.promotion.enabled` | true | 晋升总开关 |
| `xtfcg.ai.memory.promotion.semantic-min-confidence` | 0.8 | 语义记忆准入置信度 |
| `xtfcg.ai.memory.promotion.episodic-min-confidence` | 0.6 | 情景记忆准入置信度 |
| `xtfcg.ai.memory.longterm.recall-top-k` | 5 | 长期记忆召回条数 |
| `xtfcg.ai.memory.longterm.min-score` | 0.55 | 召回相似度下限 |
| `xtfcg.ai.memory.longterm.episodic-retention-days` | 180 | 情景记忆保留期 |
| `xtfcg.ai.memory.longterm.audit-retention-days` | 365 | 审计保留期 |
| `xtfcg.ai.memory.debug-api.enabled` | false | 调试/演示接口开关 |

现有 `xtfcg.ai.memory.max-tokens / keep-tokens / min-summary-tokens / consolidate-enabled` 仅作为滚动摘要适配器的内部配置保留，不再直接决定短期记忆结构。

---

## 13. 验收标准

| 需求 | 承接契约 | 验收方式 |
|---|---|---|
| 工作记忆：区分上下文窗口与记忆系统 | `ContextBundle` vs `TaskState/SessionState` | 省略上下文区块不影响持久状态；重新装配可恢复 |
| 工作记忆：真实压缩 | `TaskState` 结构化字段 + 滚动摘要 | 超预算后仍有目标/约束/计划/待办；原始工具输出转引用 |
| 工作记忆：可序列化、可恢复 | `TaskSnapshot` + `ResumeView` + `schemaVersion` | 序列化往返一致；中断后续跑 |
| 短期：session/task 隔离、TTL、清理 | `MEM:SESSION` / `MEM:WORKING` + `cleanup` | 两任务互不污染；过期后读不到；清理计数 |
| 短期：结构化任务状态而非聊天记录 | `SessionState` 无消息列表 | schema 评审 + 单测 |
| 短期：完整晋升演示 | `MemoryCandidate` + `AdmissionDecision` | 五类候选的接受/拒绝矩阵 |
| 长期：语义/情景分离 | `SemanticMemory` / `EpisodicMemory` | 两类分别写入、分别检索 |
| 长期：准入机制 | 模型只产候选，规则层裁决 | 模型无写端口；拒绝候选有审计 |
| 长期：冲突裁决 + 变更历史 | 可信度 → 时间 → 审计 | 三种冲突场景演示 |
| 长期：可删除、可审计 | 软删除/物理删除 + `memory_audit` | 删除后检索不可见；审计链可查 |

---

## 14. 实施边界

本轮不写实现代码。下次按以下模块顺序拆实施计划：

1. `memory.api` 契约与 `TaskState / SessionState / MemoryCandidate` 数据模型；
2. 工作记忆：快照、恢复、结构化压缩；
3. 短期记忆与晋升：会话状态、TTL、候选提取、准入规则；
4. 长期记忆：语义/情景存储、冲突裁决、审计、删除；
5. 上下文装配与 Agent 接线；
6. 调试 REST、演示场景与测试。

每步保持契约不变；如实现中发现契约需要调整，先改本文档再改代码。
