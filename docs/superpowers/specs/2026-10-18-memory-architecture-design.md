# 记忆模块三层架构设计（v2）

- 日期：2026-10-18（v1）；2026-10-28（v2 修订）
- 状态：设计稿（v2 已按 2026-10-28 核查意见修订；7 项决策已确认，待拆实施计划）
- 范围：工作记忆 / 短期记忆 / 长期记忆的架构框架与模块间契约
- 非范围：摘要算法、具体 SQL DDL、缓存实现、代码级实现顺序

> 本文只固定分层、职责、接口、数据契约、生命周期与验收边界。接口签名和数据形状是契约；内部算法与存储实现可以替换，但不得改变契约语义。

---

## 0. v2 修订摘要

| # | v1 方案 | v2 方案 | 主要影响 |
|---|---|---|---|
| 1 | 工作记忆用 `StatePatch.expectedVersion` 乐观并发，单一 `TaskSnapshot` 作为恢复源 | 按 `groupId` 分区写入，分区内单写者；任务结束/读取时**确定性合并**。`TaskSnapshot` 降为内部缓存（不对外暴露），对外只提供 `ResumeView` | 删除乐观锁、`ConcurrentUpdate`、版本回退；新增 `GroupPartition`、`PartitionWrite` 与确定性合并规则 |
| 2 | 短期记忆只存结构化状态，不存原始消息列表 | Redis 保留最近 **20 条原文**滑动窗口 + **滚动摘要并存**（摘要不替代原文）；实体追踪表挂在 `TaskState.entities` | `SessionState` 新增 `recentMessages`；摘要从"替代"改为"并行补充"；`ConsolidatingChatMemory` 的窗口策略改造 |
| 3 | 长期记忆拆 `memory_semantic` / `memory_episodic` / `memory_audit` 三表 | 语义/情景/审计合并为单表 `memory_record`（`record_type` 区分，字段按类型可空）；用户偏好独立存 `user_preference`（非向量表），`ContextAssembler` 每次装配固定注入，不参与向量检索 | 三表方案废止；新增 `UserPreference`、`PreferenceService`、`USER_PREFERENCES` 固定段 |

v1 中以下概念在 v2 废止或改写：

- `StatePatch` / `expectedVersion` / `ConcurrentUpdate`：不再存在。
- "短期记忆不存原始消息列表"：改为"保留最近 20 条原文 + 滚动摘要并存"。
- `memory_semantic` / `memory_episodic` / `memory_audit` 三张物理表：改为单表 `memory_record`。
- `TaskSnapshot` 作为恢复源：改为分区派生的内部缓存；对外只提供 `ResumeView`。

---

## 1. 背景与目标

现有记忆模块由三块拼成：

- `ConsolidatingChatMemory`：按 token 预算压缩的会话消息列表；
- `TaskCheckpointStore`：每会话单槽的任务断点；
- `ResearchMemoryService`：单张 `research_memory` 向量表的研究结论沉淀。

它解决了"多轮对话能记住上一轮"和"历史结论能检索"，但还不是一套完整的三层记忆系统：工作记忆没有结构化任务状态，短期记忆缺少原文窗口与摘要的明确分工，长期记忆只有单一向量表，缺少准入、冲突裁决、删除与审计。

v2 要达成：

1. 明确区分"上下文窗口"和"记忆系统"。
2. 工作记忆以结构化任务状态为主，按执行分组分区写入，支持确定性合并、可序列化、可恢复。
3. 短期记忆按 session / task 隔离，保留最近 20 条原文滑动窗口，同时维护滚动摘要；两者并存、互为补充。
4. 实体追踪作为 `TaskState` 的一部分，跨子任务合并，带证据。
5. 任务结束时演示一次完整晋升：只有有证据的高价值信息进入长期层。
6. 长期层单表承载语义记忆、情景记忆与审计；用户偏好独立存储，固定注入，不参与向量检索。
7. 模型不能直接写长期记忆：模型只产候选 + 置信度 + 依据，规则层裁决。
8. 同一键的新旧值按"来源可信度 + 置信度 + 时间新旧"裁决，并保留变更历史。
9. 长期记忆可删除、可审计，并提供调试 REST 与单测作为演示入口。

---

## 2. 设计原则

1. **上下文窗口不是记忆层。** 上下文窗口是每次 LLM 调用前的临时投影，有 token 预算、不持久化；记忆系统才是持久层。
2. **Agent 不直接碰存储。** Agent 只依赖 `memory.api`；Redis、PostgreSQL、向量库都藏在存储适配器后面。
3. **结构化状态优先。** 能进 schema 的信息进 schema；自然语言摘要只作辅助，不作为恢复与审计的依据。
4. **压缩不是截断。** 任何超预算都通过"摘要、关键信息抽取、转 artifact 引用"之一处理。
5. **分区写入 + 确定性合并。** 工作记忆不做跨写者的读-改-写：同一 `groupId` 只有一个写者；合并只依赖分区集合，不依赖写入到达顺序，不调用 LLM。
6. **写长期记忆必须过准入。** 模型没有长期记忆写端口；候选与裁决分离。
7. **裁决确定、可回放。** 晋升、冲突、删除都留下规则结果与审计记录，演示可重复。
8. **记忆故障不阻断主任务。** 读失败降级为空，写失败记录并继续；长期写入原子化，不留半条记录。
9. **偏好是固定指令，不是向量记忆。** 用户偏好直接读 `user_preference`，每次装配固定注入；不与研究记忆混在同一召回通道。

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
┌───────▼────────┐ ┌────▼──────────┐ ┌──▼───────────────────────┐
│ Working        │ │ Short-Term    │ │ Promotion                │
│ Memory         │ │ Memory        │ │ 候选提取 + 准入裁决       │
│ 分区 + 合并     │ │ 窗口 + 摘要    │ │ 无独立存储               │
└───────┬────────┘ └────┬──────────┘ └──┬───────────────────────┘
        │               │               │
  Redis MEM:WORKING  Redis MEM:SESSION   │
  :{taskId}:{groupId}  :{conversationId} │
        │               │               ▼
        │               │      ┌──────────────────────────────┐
        │               │      │ Long-Term Memory             │
        │               │      │ memory_record（单表）         │
        │               │      │ + user_preference（非向量）   │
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
| 工作记忆 | 单个 task，任务结束后保留分区快照 | 目标、约束、计划、工具结果引用、待办、事实、实体 | 不存原始长文本与完整工具输出 |
| 短期记忆 | 会话（可跨 task） | 最近 20 条原文、滚动摘要、任务引用、临时约束 | 不存 ReAct 内部过程消息 |
| 长期记忆 | 跨会话 | 语义记忆、情景记忆、审计、用户偏好 | 不存无证据的模型猜测与一次性要求 |

---

## 4. 身份与生命周期

### 4.1 标识

| 标识 | 来源 | 作用域 | 契约 |
|---|---|---|---|
| `conversationId` | 客户端（沿用现有契约） | 会话 / 短期记忆 | 跨连接复用；缺失或非法时回退到本次连接 ID |
| `taskId` | 服务端每轮生成 | 工作记忆 / 任务隔离 | 不透明字符串；任务开始前生成；全链路传递 |
| `groupId` | 服务端（Planner 派发时生成） | 工作记忆分区 | **分区键，必须保证同一分区只有一个写者**；串行子任务每节点一个，并行批内每个子任务各一个派生子 ID |
| `batchId` | 服务端（Planner 并行批标识） | 工作记忆展示/合并排序 | 同一并行批共享；由现有 Planner 的 `groupId` 承接 |
| `stepId` | 服务端 | 工作记忆内步骤 | 每次子任务或工具调用一个 |
| `ownerKey` | 服务端解析 | 长期记忆/偏好归属 | 语义/偏好必填：`CONVERSATION` 用 `conversationId`，`PROJECT` 用 `projectId`；语义 `GLOBAL` 用 `"global"`；偏好 `GLOBAL` 用 `userId`（无则 `default-owner`，未配置回退 `conversationId`） |
| `scope` | 晋升时裁决 | 长期记忆/偏好可见范围 | `CONVERSATION / PROJECT / GLOBAL` |

`userId` 为可选客户端字段（与 `conversationId` 同级校验）；老客户端不传时按 `ownerKey` 规则回退，不影响现有行为。
`userId` 与 `conversationId` 同级校验：允许字母/数字/下划线/连字符、长度 ≤128；非法值按未传处理，不影响老客户端。

**单写者契约（关键）**：

- `groupId` 不是"并行批标识"，而是"写分区标识"。
- 现有 Planner 的并行批 `groupId` 在 v2 中改名为 `batchId`，批内每个子任务派生独立的 `groupId`（如 `"{batchId}#{subTaskIndex}"`）；串行子任务用 `"solo#{ordinal}"`。
- **Planner 派发时必须保证并行批内每个子任务的 `groupId` 两两不同，禁止复用 `batchId` 作为 `groupId`**；实现侧加断言/单测，不能只靠文档约定。
- 任务根状态（目标、初始约束、计划骨架）由 Planner 写入 `groupId = "root"` 分区。
- 同一 `groupId` 的任何时刻只有一个写者；违反时存储层按 `seq` 拒绝过期写入并告警，但这只是兜底，不是调用方可见的并发控制。

同一 `conversationId` 同时只允许一个运行中任务（沿用现有并发守卫）。不同 task 的分区互不覆盖。

### 4.2 生命周期

```text
用户消息
  → 服务端生成 taskId、解析 ownerKey
  → TaskMemoryCoordinator.begin(conversationId, userText)
       ├─ 加载 SessionState
       ├─ 若存在 unfinishedTaskId，读取该任务全部分区并合并出 ResumeView
       └─ 创建本任务 root 分区
  → ContextAssembler.assemble(...) 得到 ContextBundle
  → Agent ReAct 循环
       ├─ 每个子任务完成：onStepCompleted(taskId, PartitionWrite)
       ├─ 需要最新状态时：merge(taskId)（只读派生）
       └─ 并行批结束：批内分区各自写入完成，按 batchId 归并展示
  → 任务正常结束：onTaskFinished(taskId, TaskOutcome)
       ├─ 最终合并
       ├─ 会话状态合并
       └─ 晋升（提取 → 准入 → 写长期/偏好 → 审计）
  → 任务取消/失败：onTaskCancelled(taskId, reason)
       ├─ 写终态分区
       └─ 不晋升，保留分区供续跑
```

契约：

- `onTaskFinished` / `onTaskCancelled` 对同一 `taskId` 幂等；重复调用不得产生第二次晋升或第二条终态审计。
- 任务正常结束才允许晋升；取消、失败、超时只保留分区与 `ResumeView`，不写长期记忆。
- 任务开始时的恢复是"注入 `ResumeView`，由模型按用户语义决定是否接续"，不在代码里强制续跑。
- `merge` 是只读派生，任何时刻可调用；不得因为合并而修改分区。

---

## 5. 模块职责与依赖规则

| 模块 | 职责 | 对外契约 | 依赖 |
|---|---|---|---|
| `memory.api` | Agent 唯一可见面 | `TaskMemoryCoordinator`、`ContextAssembler`、DTO | 无 |
| `memory.working` | 任务级分区写入、合并、恢复视图 | `WorkingMemoryService`、`WorkingMemoryMerger` | Redis、api DTO |
| `memory.shortterm` | 会话级原文窗口、滚动摘要、TTL | `SessionMemoryService` | Redis、摘要端口 |
| `memory.promotion` | 任务结束后的候选提取与准入裁决 | `MemoryCandidateExtractor`、`AdmissionService` | working 读端口、longterm 写端口、preference 写端口 |
| `memory.longterm` | 语义/情景记录、冲突裁决、审计、删除 | `LongTermMemoryService` | PostgreSQL、嵌入端口 |
| `memory.preference` | 用户偏好读写、冲突、删除、审计 | `PreferenceService` | PostgreSQL（非向量） |
| `memory.context` | 只读装配上下文窗口 | `ContextAssembler` | 三层读端口 + 偏好读端口 |
| `memory.admin` | 调试/审计 REST | Admin API | 各层读/删除端口 |
| `memory.storage` | Redis/PG 适配器 | 实现各 Store 接口 | 基础设施 |
| `memory.config` | 配置绑定 | `MemoryProperties` | 无 |

依赖方向固定：

```text
agent → memory.api → working / shortterm / promotion / longterm / preference / context
promotion → longterm.api（只经准入后的写端口）
          → preference.api（只经准入后的写端口）
context → working.read / shortterm.read / longterm.read / preference.read
admin → 各层 read/delete
```

禁止反向依赖；禁止 Agent 直接 import `memory.longterm`、`memory.preference` 或 `memory.storage`。

---

## 6. 数据契约

### 6.1 工作记忆

#### TaskState（合并后的完整状态）

```text
TaskIdentity { conversationId, taskId }

TaskState {
  schemaVersion: string
  identity: { conversationId, taskId }
  goal: string
  constraints: Constraint[]
  plan: PlanItem[]
  toolResults: ToolResultRef[]
  todos: Todo[]
  facts: Fact[]
  entities: Entity[]
  openQuestions: string[]
  rollingSummary: string
  status: RUNNING | SUCCEEDED | FAILED | CANCELLED
  step: int
  createdAt, updatedAt: timestamp
}

Constraint { id, text, source, evidenceRefs[], temporary: bool }
PlanItem   { id, agent, description, status, dependsOn[], resultRef, round, ordinal, maxStep, groupId }
ToolResultRef { stepId, tool, status, summary, artifactRef, observedAt }
Todo       { id, text, status }
Fact       { key?, text, evidenceRefs[], confidence, source }
Entity     { key, type, name, attributes, evidenceRefs[], confidence, source, firstSeenRound, updatedAt }
```

契约：

- `goal / constraints / plan / toolResults / todos / facts / entities` 是必选压缩载体；原始工具输出不整段进入状态，只保留摘要 + `artifactRef`。
- `facts` 与 `entities` 必须带 `evidenceRefs`；没有证据的模型猜测不得进入。
- 集合必须有上限；溢出时只能"摘要 / 抽取 / 转 artifact 引用"，不允许简单截断。
- `schemaVersion` 随分区持久化；读取方遇到不兼容版本必须降级，不得崩溃。
- `TaskState` 不再有 `version` 字段；并发控制由"分区单写者 + 合并规则"承担。

#### GroupPartition（分区写入载体）

```text
GroupPartition {
  schemaVersion: string
  identity: { conversationId, taskId, groupId }
  batchId?: string
  ordinal: int
  writer: string
  round: int
  seq: long
  status: RUNNING | COMPLETED | FAILED | CANCELLED
  state: PartialTaskState
  updatedAt: timestamp
}

PartialTaskState {
  goal?: string
  constraintsAdd?: Constraint[]
  constraintsRemove?: string[]
  planUpsert?: PlanItem[]
  toolResultsAdd?: ToolResultRef[]
  todosUpsert?: Todo[]
  todosRemove?: string[]
  factsAdd?: Fact[]
  entitiesUpsert?: Entity[]
  openQuestionsAdd?: string[]
  resolveQuestions?: string[]
  rollingSummary?: string
}
```

契约：

- `groupId` 分区必须单写者；`ordinal` 是任务内唯一派发序号，由 Planner 生成，用于合并排序。
- `seq` 分区内单调递增；存储层只接受大于已存值的写入，重复/过期写入忽略并告警。
- `writeId` 是幂等键：同一 `writeId` 重复提交不得重复追加。
- 分区写入不要求读-改-写全量状态；只提交增量 `PartialTaskState`。
- 每次写入刷新分区 TTL；任务终态由终态分区（`groupId = "__terminal__"`）记录，不改写历史分区。
- 合并只读；不得因为合并而删除/回写分区。

#### PartitionWrite

```text
PartitionWrite {
  writeId: string
  taskId: string
  groupId: string
  seq: long
  partial: PartialTaskState
  observedAt: timestamp
}
```

#### ResumeView（对外恢复视图）与 TaskSnapshot（内部缓存）

```text
ResumeView {
  targetTask: string
  subTaskChain: SubTaskSnapshot[]
  executedIndex: int
  finished: bool
  updatedAt: timestamp
}

SubTaskSnapshot { agent, subTask, maxStep, result, groupId, round, ordinal, status }

TaskSnapshot {          // memory.working 内部缓存，不属于对外契约
  schemaVersion: string
  taskId: string
  mergedState: TaskState
  finished: bool
  updatedAt: timestamp
}
```

契约：

- **`ResumeView` 是唯一的对外恢复视图**：由 `unfinishedTaskId` 对应的分区集合派生，承接现有 `TaskCheckpoint` 的续跑语义；`finished=true` 的分区集合不作为续跑来源。
- `TaskSnapshot` **降为 `memory.working` 内部缓存**，只用于缓存合并后的 `TaskState`，可随时丢弃/重建；不得出现在 `memory.api`、管理 REST、WebSocket 消息或任何对外 DTO 中。
- `TaskSnapshot` 不是写入载体、不是恢复源；分区集合才是唯一事实源。
- 序列化/反序列化必须往返一致；读取方遇到不兼容版本降级为"无恢复视图"，不得崩溃。
- 分区写入失败不阻断任务，但必须记录降级日志。

### 6.2 短期记忆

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

RecentMessage { role: USER | ASSISTANT, text, taskId?, at }
TaskRef { taskId, goal, status, summary, artifactRefs[], endedAt }
```

契约：

- **保留原文窗口。** `recentMessages` 保存最近 `window-size`（默认 20）条用户/助手原文，FIFO 淘汰；只存用户输入与最终结果，不存 ReAct 内部过程消息。
- **摘要与原文并存。** `rollingSummary` 由被窗口淘汰的消息增量摘要而成；它不替代窗口，注入时作为独立区块出现。
- **摘要失败不丢消息。** 淘汰触发摘要失败时，被淘汰消息暂存于有界 overflow（默认最多 40 条），下轮重试；不得静默丢弃。overflow 超限时，最早的消息以固定格式追加到 `rollingSummary` 摘录（不调用 LLM）并告警，确保内容不静默丢失。
overflow 持久化在 `SessionState.overflowMessages` 中，随会话键一起写入；它只用于重试，不进入上下文装配。
- `rollingSummary` 超过 `summary-max-chars` 时优先重新摘要；摘要失败则保留原文，不截断。
- `taskRefs` 是任务索引，最多 N 条，FIFO 淘汰；同一 `taskId` 重复合并只更新不新增。
- `activeConstraints` 保存本会话有效的一次性/临时约束，不自动晋升；可随任务结束标记失效。
- 滑动 TTL（默认 7d）在每次写入时刷新；Redis TTL 是第一道防线，`cleanup` 负责索引与过期引用清理。

### 6.3 实体追踪

```text
Entity {
  key: string                 // 归一化唯一键，如 "ORG:acme" / "METRIC:revenue"
  type: PERSON | ORGANIZATION | PRODUCT | METRIC | TERM | OTHER
  name: string
  attributes: Map<string, string>
  evidenceRefs: EvidenceRef[]
  confidence: double
  firstSeenRound: int
  updatedAt: timestamp
}
```

契约：

- 实体表不是独立存储，挂在 `TaskState.entities` 上，随分区写入、随合并汇总。
- `key` 归一化规则由实现决定，但必须稳定：同一实体跨子任务命中同一 `key`。
- 无 `evidenceRefs` 的实体不得进入合并结果；模型推断实体必须带证据。
- 单任务实体数上限 `working.max-entities`；溢出时保留高置信度/高证据数实体，其余转 `rollingSummary` 摘要。
- `attributes` 按键合并；同一属性冲突按 6.1 的合并规则裁决。
- 实体不单独晋升长期记忆；情景记忆摘要可引用关键实体。

### 6.4 晋升候选

```text
MemoryCandidate {
  candidateId: string
  type: SEMANTIC | EPISODIC | PREFERENCE
  scope: CONVERSATION | PROJECT | GLOBAL
  ownerKey?: string
  memoryKey?: string
  value: string
  summary?: string
  confidence: double
  source: USER_EXPLICIT | VERIFIED_TOOL | REPORT_ARTIFACT | MODEL_INFERENCE | CHITCHAT
  evidence: EvidenceRef[]
  temporary: bool
  observedAt: timestamp
  originTaskId, originConversationId
  userId?: string           // 服务端解析的偏好归属用户（GLOBAL 偏好写入口径）
}

EvidenceRef {
  kind: MESSAGE | TOOL_RESULT | ARTIFACT | REPORT | PREFERENCE
  ref: string
  quote?: string
  observedAt: timestamp
}
```

契约：

- 语义记忆与用户偏好必须提供 `memoryKey`；情景记忆以 `originTaskId` 定位，`memoryKey` 可为空。
- `evidence` 不得为空；没有证据的候选只能进入审计，不能进入长期记忆或偏好表。
- `confidence` 是模型给出的置信度，不是最终裁决结果。
- **模型不能直接写长期记忆或偏好。** 模型只能输出候选；写入必须经过 `AdmissionService`。
- 偏好候选必须来自 `USER_EXPLICIT`（用户明确表达，如"以后报告都用中文"），并带原文引用；`temporary=true` 的偏好只留在 `SessionState.activeConstraints`。
- 偏好候选的 `ownerKey` 由服务端按 4.1 规则解析；调用方自报的 `ownerKey` 不得覆盖服务端解析结果。

### 6.5 准入结果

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

| 顺序 | 规则 | 行为 |
|---|---|---|
| 1 | `EVIDENCE_REQUIRED` | 无证据直接拒绝 |
| 2 | `KEY_REQUIRED` | 语义/偏好必须有 `memoryKey`；情景必须有 `originTaskId` |
| 3 | `SOURCE_TRUST` | `USER_EXPLICIT > VERIFIED_TOOL > REPORT_ARTIFACT > MODEL_INFERENCE > CHITCHAT`；`MODEL_INFERENCE` 与 `CHITCHAT` 默认拒绝 |
| 4 | `PREFERENCE_CONSENT` | 偏好只接受 `USER_EXPLICIT`；模型推断/寒暄一律拒绝 |
| 5 | `CONFIDENCE_THRESHOLD` | 语义 ≥ 0.8，情景 ≥ 0.6，偏好 ≥ 0.9（默认值，可配置） |
| 6 | `NOT_TEMPORARY` | `temporary=true` 或一次性要求不晋升 |
| 7 | `NO_CHITCHAT` | 寒暄、无信息量内容不晋升 |
| 8 | `SCOPE_ALLOWED` | 只有满足证据等级才允许提升到 `PROJECT/GLOBAL`；偏好默认只允许 `CONVERSATION` 或 `GLOBAL` |

实现约定（Stage 4）：
- `SOURCE_TRUST` 仅放行 `USER_EXPLICIT / USER_CONFIRMED / VERIFIED_TOOL / REPORT_ARTIFACT`；`MODEL_INFERENCE / CHITCHAT / LEGACY` 一律拒绝。
- `NO_CHITCHAT` 在来源为 `CHITCHAT` 或 `value/summary` 均为空时拒绝。
- `SCOPE_ALLOWED`：`PROJECT` 在 projectId 上下文就绪前一律拒绝；语义/情景提升到 `GLOBAL` 要求来源可信度不低于 `VERIFIED_TOOL`；偏好提升到 `GLOBAL` 仅接受 `USER_EXPLICIT`；`CONVERSATION` 要求 `ownerKey` 与当前会话一致。

被拒绝的候选写入 `memory_record` 的 `AUDIT` 行（`action=REJECT`），但不进入长期记忆检索，也不进入偏好表。

### 6.6 长期记忆记录与用户偏好

#### MemoryRecord（单表逻辑模型）

```text
MemoryRecord {
  id
  recordType: SEMANTIC | EPISODIC
  scope
  ownerKey            // 语义必填；语义 GLOBAL 固定用 "global"
  memoryKey?          // 语义必填
  taskId?             // 情景必填，幂等键
  conversationId?
  goal?
  value?              // 语义值
  summary?            // 情景摘要
  outcome?            // 情景结果
  confidence
  source
  evidence[]
  artifactRefs[]
  version
  status: ACTIVE | DELETED
  validFrom, updatedAt, deletedAt?, expiresAt?
}
```

#### AuditEntry（逻辑模型，物理上存于 memory_record 的 AUDIT 行）

```text
AuditEntry {
  auditId
  memoryType: SEMANTIC | EPISODIC | PREFERENCE
  memoryId?
  candidateId?
  memoryKey?
  action: INSERT | UPDATE | DELETE | REJECT | PURGE
  oldValue?
  newValue?
  decisionFactors: { sourceCredibility, confidence, observedAt, evidenceCount }
  reason, actor, createdAt
}
```

#### UserPreference（独立表，非向量）

```text
UserPreference {
  id
  scope: CONVERSATION | PROJECT | GLOBAL
  ownerKey
  prefKey
  prefValue
  confidence
  source
  evidence[]
  version
  status: ACTIVE | DELETED
  validFrom, updatedAt, deletedAt?
}
```

契约：

- 统一枚举 `MemoryType = SEMANTIC | EPISODIC | PREFERENCE`：`LongTermMemoryService` 的 `recall/get/query` 只处理前两类；`audit` 可查询三类的审计行；`PreferenceService` 只处理 `PREFERENCE`。
- **长期研究记忆只有一张物理表 `memory_record`。** 语义、情景用 `record_type` 区分；审计/拒绝记录以 `record_type=AUDIT` 的行追加在同一张表，不再单独建 `memory_audit`；用户偏好另有独立的 `user_preference` 非向量表。
- 语义记忆以 `(scope, owner_key, memory_key)` 唯一定位当前有效值；历史值只存在 `AUDIT` 行。
- 情景记忆以 `task_id` 幂等；同一任务重复晋升返回已有记录，不重复插入。
- 审计行 append-only；除保留期清理外不提供修改/删除接口。拒绝候选的 `memory_id` 可为空，用 `candidate_id` 关联。
- 长期记忆默认不设 TTL；情景记忆可配置保留期；语义记忆可选 `expiresAt`。
- **用户偏好存 `user_preference`，不进入 `memory_record`，不生成 embedding，不参与向量检索。** 偏好以 `(scope, owner_key, pref_key)` 唯一定位当前有效值；变更与删除的审计同样写入 `memory_record` 的 `AUDIT` 行（`memory_type=PREFERENCE`）。
- 偏好作用域优先级：`CONVERSATION > PROJECT > GLOBAL`；同一 `prefKey` 只注入优先级最高的有效值。
- 偏好读取失败降级为空，不影响主任务。

### 6.7 上下文窗口

```text
ContextRequest {
  conversationId, userId?, ownerKey?, taskId, taskText,
  tokenBudget, includeLongTerm,
  sessionState?, resumeView?, preferenceCache?, semanticRecallCache?, episodicRecallCache?
}

ContextBlock {
  section: TASK | USER_PREFERENCES | RESUME_VIEW | WORKING_STATE |
           SESSION_SUMMARY | LONG_TERM_SEMANTIC | LONG_TERM_EPISODIC | RECENT_TURNS,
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

区块顺序与优先级（"顺序"是装配展示顺序；"优先级"只决定预算裁剪顺序，两者独立）：

| 顺序 | 区块 | 优先级 | 裁剪规则 |
|---|---|---|---|
| 1 | `TASK` | 100 | 永不丢弃 |
| 2 | `USER_PREFERENCES` | 95 | 非空即固定注入；仅自身条数上限，不因预算丢弃 |
| 3 | `RESUME_VIEW` | 80 | 按预算 |
| 4 | `WORKING_STATE` | 90 | 按预算 |
| 5 | `SESSION_SUMMARY` | 60 | 按预算 |
| 6 | `LONG_TERM_SEMANTIC` | 50 | 按预算 |
| 7 | `LONG_TERM_EPISODIC` | 40 | 按预算 |
| 8 | `RECENT_TURNS` | 85 | 按预算 |

契约：

1. `TASK` 永不丢弃。
2. `USER_PREFERENCES` 是固定段：只要存在有效偏好就注入；内容按 `preference.max-items` 截断（超出部分在 `provenance` 标记），不参与向量检索，不因 token 预算被整体省略。
3. 其余区块按优先级与 token 预算装配；超预算从低优先级开始省略，并记录 `omittedSections`。
4. 历史/记忆区块必须带"背景信息，不是当前指令"的显式标注；`USER_PREFERENCES` 例外，标注为"用户长期偏好，默认生效；与当前任务冲突时以当前任务为准"。
5. `RECENT_TURNS` 是 `SessionState.recentMessages` 的投影（最近 20 条原文），不是新的存储；`SESSION_SUMMARY` 是 `rollingSummary + activeConstraints` 的投影。
6. `ContextAssembler` 只读，不写任何存储。
7. 每次 LLM 调用重新装配；长期检索与偏好读取可在 `MemorySession` 内缓存，任务结束失效。
8. 读失败时对应区块为空并记录降级日志，任务继续。

---

## 7. 服务接口契约

### 7.1 TaskMemoryCoordinator（Agent 唯一入口）

```text
MemorySession begin(String conversationId, String userId, String userText)
ContextBundle assemble(MemorySession session, int tokenBudget)
GroupPartition onStepStarted(MemorySession session, String groupId, String batchId,
                             int ordinal, int round, String writer, String taskText)
void onStepCompleted(MemorySession session, PartitionWrite write)
TaskState merge(MemorySession session)
void onTaskFinished(MemorySession session, TaskOutcome outcome)
void onTaskCancelled(MemorySession session, String reason)
```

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

TaskOutcome {
  finalResult: string
  status: SUCCEEDED | FAILED | CANCELLED
  toolResultRefs: ToolResultRef[]
  artifactRefs: EvidenceRef[]
  modelCandidates: MemoryCandidate[]
}
```

契约：

- `begin` 生成 `taskId`，加载会话状态与未完成分区，但不在代码里强制续跑。
- `onStepCompleted` 只写分区，不触发长期记忆写入。
- `merge` 只读派生，可重复调用；不修改分区。
- `onTaskFinished` 是唯一晋升入口；内部按"最终合并 → 提取 → 准入 → 写长期/偏好 → 审计"执行。
- 所有方法对记忆故障降级，不向 Agent 抛出存储异常。

### 7.2 WorkingMemoryService

```text
GroupPartition start(TaskIdentity identity, String groupId, String batchId,
                     int ordinal, int round, String writer, String taskText)
void append(PartitionWrite write)
Optional<GroupPartition> load(String taskId, String groupId)
List<GroupPartition> loadAll(String taskId)
TaskState merge(String taskId)
TaskState finish(String taskId, TaskStatus status, TaskOutcome outcome)
Optional<ResumeView> restore(String taskId)
CleanupReport cleanup()
```

契约：

- 单分区单写者；`append` 用 `seq` 拒绝过期写入，用 `writeId` 去重。
- 每次 `append` 成功后刷新分区 TTL；`finish` 写终态分区。
- `merge` 只读，确定性，不调用 LLM；同一分区集合必须得到相同结果。
- `restore(taskId)` 只返回未完成或仍在保留期内的 `ResumeView`；终态任务不作为续跑来源。`unfinishedTaskId` 的解析由 `TaskMemoryCoordinator` 从 `SessionState` 完成，working 层不反查短期记忆。`TaskSnapshot` 仅作为内部缓存，不出现在接口签名中。
- 不再提供 `patch(identity, StatePatch)`、`expectedVersion`、`ConcurrentUpdate`。

### 7.3 SessionMemoryService

```text
SessionState load(String conversationId)
void addTurn(String conversationId, RecentMessage... messages)
SessionState mergeTaskOutcome(String conversationId, TaskSummary summary)
void clear(String conversationId)
CleanupReport cleanup()
```

```text
TaskSummary { taskId, goal, status, summary, artifactRefs[], endedAt }
CleanupReport { removedSessions, removedTasks, removedPartitions, removedEpisodic, removedAudit }
```

契约：

- `addTurn` 追加原文并触发窗口淘汰/摘要；写入刷新滑动 TTL。
- 摘要失败时走有界 overflow，不丢消息。
- `taskRefs` 按 FIFO 裁剪到上限；`mergeTaskOutcome` 幂等。
- `cleanup` 幂等；Redis TTL 是第一道防线，`cleanup` 负责索引、过期情景记忆、审计保留期与软删除记录。

### 7.4 Promotion

```text
List<MemoryCandidate> extract(TaskOutcome outcome, TaskState taskState, SessionState session)
AdmissionDecision evaluate(MemoryCandidate candidate, SessionState session)
```

契约：

- `extract` 同时接收规则提取结果与模型候选；模型候选必须携带 `evidence` 与 `confidence`。
- `evaluate` 是纯规则裁决，不调用 LLM，保证演示确定性。
- 裁决结果必须包含逐条 `RuleResult`，便于审计与调试。
- 偏好候选与语义/情景候选共用同一裁决入口；通过后分别写入 `user_preference` 或 `memory_record`。

### 7.5 LongTermMemoryService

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

```text
RecallQuery { query, conversationId, types[], topK, minScore, maxChars }
MemoryQuery { type, scope, ownerKey, memoryKey, keyword, limit, offset }
RecallHit { type, id, memoryKey, value, score, confidence, source, updatedAt, evidence[] }
RecallResult { hits[], omitted, degraded }
WriteResult { outcome: INSERTED | UPDATED | DUPLICATE | REJECTED_CONFLICT |
                        REJECTED_POLICY | FAILED,
              memoryId?, version?, auditId?, reason? }
WriteOutcome = INSERTED | UPDATED | DUPLICATE | REJECTED_CONFLICT | REJECTED_POLICY | FAILED
DeleteOutcome = SOFT_DELETED | PURGED | NOT_FOUND
DeleteResult { outcome: SOFT_DELETED | PURGED | NOT_FOUND, auditId? }
```

契约：

- `apply` 只接受 `accepted=true` 的准入结果；未准入候选不得调用。
- 当前值更新与审计写入在同一事务内；失败返回 `FAILED`，不留半条记录。
- 语义冲突按第 8.7 节裁决；情景记忆按 `taskId` 幂等。
- `recall` 只查询 `record_type IN (SEMANTIC, EPISODIC) AND status=ACTIVE AND embedding IS NOT NULL`；**不查询偏好**。合并语义与情景命中，返回来源与分数；排序至少考虑相似度、置信度与时效，`scope` 先过滤再参与加权；超 `maxChars` 时按契约裁剪并标记 `omitted`。
- `query` 只返回 `record_type IN (SEMANTIC, EPISODIC)` 的业务行；`audit` 强制 `record_type='AUDIT'` 过滤，不得误扫业务行。
- 库不可用时 `recall` 返回 `degraded=true` 的空结果；`apply` 返回 `FAILED`。

```text
实现约定（Stage 5）：
- `recall` 只查 `SEMANTIC / EPISODIC`；`PREFERENCE` 一律过滤。`scope` 先按可见性过滤（`GLOBAL` + 当前 `CONVERSATION`），再按相似度、置信度、更新时间排序，最后受 `maxChars` 裁剪并标记 `omitted`。
- `apply` 只处理 `SEMANTIC / EPISODIC`；`PREFERENCE` 返回 `REJECTED_POLICY`，由 `PreferenceService` 处理。
- 长期写入与审计写入在同一事务内；审计行固定 `record_type='AUDIT'`、`status='AUDIT'`。
- `auditRejection` 为已裁决拒绝的候选补写 `REJECT` 审计：`memory_id` 可为空，用 `candidate_id` 关联；审计写失败只记日志，不影响主任务。
- `MemoryQuery.type` 为空表示语义/情景全部；`PREFERENCE` 查询返回空。
- 旧 `research_memory` 与 `CHAT:*` 迁移留到 Stage 6，本阶段不改运行时读写。
```

### 7.5.1 LongTermMaintenanceService

```text
CleanupReport cleanup()
```

契约：

- 按 `long-term.episodic-retention-days` / `long-term.audit-retention-days` 清理过期情景记录与审计行。
- 清理本身必须在同一事务内写一条 `PURGE` 审计，注明清理条数；无删除时不写审计。
- 库不可用时返回全零报告，不抛出异常。

### 7.6 PreferenceService

```text
List<UserPreference> load(String conversationId, String userId)
WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision)
DeleteResult delete(long id, String actor, String reason, boolean purge)
List<AuditEntry> audit(long id)
```

契约：

- 只接受 `type=PREFERENCE` 且 `accepted=true` 的候选。
- 写入 `user_preference`，不生成 embedding，不写 `memory_record` 当前记录；变更/删除审计写 `memory_record` 的 `AUDIT` 行。
- `load` 返回当前有效偏好，按 `scope` 优先级与 `prefKey` 排序；读取失败返回空列表。
- 同一 `(scope, ownerKey, prefKey)` 更新走冲突裁决：`USER_EXPLICIT` 新值更新并 `version+1`；低可信来源拒绝。
- 偏好删除默认软删除；`purge=true` 物理删除并写 `PURGE` 审计。

实现约定（Stage 7）：`PreferenceService.apply` 的 GLOBAL 偏好归属优先取服务端填充的 `MemoryCandidate.userId`；为空时回退 `default-owner`，仍未配置回退 `originConversationId`。调用方自报的 `ownerKey` 不参与写入归属。

### 7.7 ContextAssembler

```text
ContextBundle assemble(ContextRequest request)
```

契约：

- 只调用各层读端口，不写任何存储。
- 区块顺序固定：`TASK → USER_PREFERENCES → RESUME_VIEW → WORKING_STATE → SESSION_SUMMARY → LONG_TERM_SEMANTIC → LONG_TERM_EPISODIC → RECENT_TURNS`。
- `USER_PREFERENCES` 直接从 `PreferenceService.load` 读取，固定注入；不得走 `recall`。
- 每个区块带 `provenance`，便于日志与调试。
- `TASK` 与 `USER_PREFERENCES` 永不因预算省略；其余按优先级与预算裁剪，记录 `omittedSections`。

实现约定（Stage 6）：

- `ContextRequest` 可携带 `sessionState / resumeView / preferenceCache / semanticRecallCache / episodicRecallCache`；为空时由 `ContextAssembler` 自行读取，非空时直接使用（任务内稳定数据只读一次）。
- `TASK` 区块只用于装配结果，不再由 Agent 重复注入记忆区——Agent 的当前任务仍在主 UserMessage 中。
- `MemoryContextRenderer` 把除 `TASK` 外的区块按固定顺序拼成一条 SystemMessage，放在记忆栅栏之后。
- 每次 LLM 调用前重新装配并原位替换该 SystemMessage，反映最新工作记忆。

---

## 8. 关键行为契约

### 8.1 上下文窗口与记忆系统

- 上下文窗口 = `ContextBundle`，每次 LLM 调用临时生成，有 token 预算，不持久化。
- 记忆系统 = `TaskState` 分区 / `SessionState` / `MemoryRecord` / `UserPreference`，有 schema、TTL、审计。
- 上下文窗口省略某个区块，不影响记忆系统中的持久状态；下一次调用可重新装配。

### 8.2 分区写入与最终合并

#### 写入

1. Planner 为每个执行单元分配唯一 `groupId`：
   - 根状态：`groupId = "root"`；
   - 串行子任务：`groupId = "solo#{ordinal}"`；
   - 并行批：`batchId` 沿用现有 Planner 的 `groupId`，批内每个子任务 `groupId = "{batchId}#{subTaskIndex}"`。
   - 派发断言：同一批内 `groupId` 两两不同、`batchId` 相同；禁止把 `batchId` 直接当 `groupId`。
2. 子任务执行期间只向自己的分区追加 `PartitionWrite`；不同分区之间没有共享写。
3. 存储层以 `writeId` 去重、以 `seq` 拒绝过期写入；同一分区出现并发写属于契约违规，记录告警并保留 `seq` 较大者。
4. 分区写入失败只记录降级日志，任务继续；最终合并允许缺失分区，并在 `omittedPartitions` 中标注。

#### 合并

`merge(taskId)` 读取该任务全部分区（含终态分区），按以下规则合并：

1. 过滤 `schemaVersion` 不兼容或损坏的分区，记入 `omittedPartitions`。
2. 按 `(round, ordinal, groupId)` 排序；`"root"` 固定最前。
3. `goal`：取排序后第一个非空值；后续冲突值忽略并告警（任务目标不可变）。
4. `constraints`：按 `id` 合并；同 id 冲突按 `(sourceRank, evidenceCount, observedAt, valueHash)` 全序裁决（`observedAt` 取证据最新时间，无证据时取分区 `updatedAt`）；`constraintsRemove` 作为墓碑最后应用。
5. `plan`：按 `id` upsert；`status` 只允许单向推进（`PENDING → RUNNING → DONE/FAILED`），`resultRef` 取最新非空值。
6. `toolResults`：按 `stepId` 去重追加；超过 `max-tool-results` 时保留最新 N 条，被淘汰条目在 `rollingSummary` 追加"省略 N 条早期工具结果"说明，不调用 LLM。
7. `todos`：按 `id` upsert；`status` 单向推进；`todosRemove` 墓碑最后应用。
8. `facts`：按 `key` 合并；冲突按 `(sourceRank, confidence, observedAt, valueHash)` 全序裁决（`observedAt` 同上）；无 `key` 的按 `text` 去重。
9. `entities`：按 `key` 合并；`attributes` 按键合并，冲突按 `(sourceRank, confidence, updatedAt, valueHash)`；`evidenceRefs` 取并集；超过 `max-entities` 时保留置信度/证据数最高者。
10. `openQuestions`：并集减去 `resolveQuestions`。
11. `rollingSummary`：按排序拼接各分区摘要，去重，受 `summary-max-chars` 限制；合并本身不调用 LLM，超限时由后续装配/摘要任务异步压缩。
12. `status`：终态分区存在时以其为准；否则为 `RUNNING`。

**确定性契约**：

- 合并结果只依赖分区集合，不依赖写入到达顺序；同一集合重复合并结果一致。
- 合并是纯函数（除读取分区外无副作用），不写存储、不调用 LLM。
- 全序裁决的 `valueHash` 用于完全平局，保证结果可复现。

#### 恢复

- `restore(taskId)` 读取该任务全部分区并 `merge`，派生出 `ResumeView`；`taskId` 来自 `TaskMemoryCoordinator` 解析的 `SessionState.unfinishedTaskId`。
- `finished=true` 或超过 TTL 的分区集合不作为恢复来源。
- 恢复只注入 `ResumeView`，是否接续由模型按用户语义决定。
- 分区集合是唯一事实源；`TaskSnapshot` 仅作为 `memory.working` 内部缓存，可丢弃/重建，不对外暴露。

### 8.3 短期记忆窗口与滚动摘要

- **窗口**：`recentMessages` 保存最近 `window-size`（默认 20）条原文，FIFO；只存用户输入 + 最终结果。
- **摘要**：窗口淘汰的消息交给 `MemorySummarizer`，与已有 `rollingSummary` 合并；成功则更新摘要，失败则进入有界 overflow 重试。
- **并存**：装配时 `SESSION_SUMMARY` 与 `RECENT_TURNS` 两个区块同时出现；摘要不替代窗口，窗口也不因摘要存在而缩小。
- **触发**：
  - 新增消息导致 `recentMessages.size() > window-size` 时淘汰最旧消息并摘要；
  - `rollingSummary` 超过 `summary-max-chars` 时重新摘要；
  - 摘要失败优先重试；overflow 超限时把最早消息以固定格式追加到 `rollingSummary` 摘录并告警，不静默丢消息。
- **隔离**：短期记忆按 `conversationId` 隔离；同一 conversation 同时只允许一个运行任务；不同 task 的原文按 `taskId` 标记，便于任务结束后清理或引用。
- **实体表**：不在短期记忆中；实体属于 `TaskState.entities`，随工作记忆分区持久化与合并。

### 8.4 压缩

- 工作记忆采用**结构化状态为主 + 分区滚动摘要为辅**：
  - 主压缩：目标/约束/计划/工具结果/待办/事实/实体进入 `TaskState`；原始长输出转 `summary + artifactRef`。
  - 辅助压缩：分区内对话类上下文超预算时生成 `rollingSummary`；摘要失败保留原状态，不丢结构化字段。
- 短期记忆采用**原文窗口 + 滚动摘要并存**：窗口本身是固定上限的原文保留，摘要只覆盖被淘汰部分，不替代窗口。
- 上下文窗口按预算裁剪区块，`TASK` 与 `USER_PREFERENCES` 不裁。
- 任何溢出都必须经过"摘要、关键信息抽取、转引用"之一，**禁止仅靠截断**。
- 压缩结果必须可序列化；恢复以结构化状态为准，摘要只补背景。

### 8.5 晋升

只在任务正常结束（`status=SUCCEEDED`）时触发；`FAILED` / `CANCELLED` 不晋升：

```text
TaskOutcome
  → 最终 merge(TaskState)
  → MemoryCandidateExtractor.extract()
      ├─ 规则提取：用户明确陈述、已验证工具结果、报告产物、用户偏好
      └─ 模型候选：candidate + confidence + evidence
  → AdmissionService.evaluate() 逐条裁决
  → LongTermMemoryService.apply()      仅接收 accepted 的 SEMANTIC/EPISODIC
  → PreferenceService.apply()          仅接收 accepted 的 PREFERENCE
  → 审计记录：ACCEPT / REJECT 全部留痕
```

演示必须覆盖六类输入：

| 输入 | 期望 |
|---|---|
| 用户明确偏好（如"以后报告都用中文"） | 接受，写入 `user_preference` |
| 工具验证过的事实 | 接受，写入语义或情景记忆 |
| 寒暄（"你好"） | 拒绝 |
| 模型猜测（无证据） | 拒绝 |
| 一次性临时要求（"这次先给我 3 条"） | 拒绝晋升，仅留在会话状态 |
| 用户临时偏好（"这次用英文"） | 拒绝写入偏好表，仅留在 `activeConstraints` |

### 8.6 准入规则

- 规则层是确定性的；模型只提供候选、置信度、依据。
- 证据缺失、来源不可信、置信度不足、临时要求、寒暄，均拒绝。
- 拒绝的候选写审计，方便演示与排障；不得进入长期检索或偏好表。
- 规则阈值可配置，但规则顺序与语义不可被配置绕过。

### 8.7 冲突裁决

#### 语义记忆

同一 `(scope, owner_key, memory_key)` 出现新候选时：

1. 无当前值 → `INSERT`。
2. 有当前值 → 比较来源可信度，高者胜。
3. 可信度相同 → 比较 `confidence`，高者胜。
4. 仍相同 → 比较 `observedAt`，新者胜。
5. 仍相同 → 保留当前值（确定性 tie-break）。
6. 败者返回 `REJECTED_CONFLICT`，写审计，当前值不变。
7. 胜者更新当前值、`version + 1`，旧值写入 `AUDIT` 行（动作 `UPDATE`）。

#### 情景记忆

- 以 `task_id` 幂等；重复晋升返回 `DUPLICATE`，不重复插入。
- 同一任务的新版本若证据更充分，可按 `UPDATE` 覆盖摘要并留审计；默认不覆盖。

#### 用户偏好

- 同一 `(scope, owner_key, pref_key)` 只允许一个 `ACTIVE` 值。
- 新候选必须 `USER_EXPLICIT`；低可信来源直接拒绝。
- 新值更新当前值、`version + 1`，旧值写 `AUDIT` 行；审计 `memory_type=PREFERENCE`。
- 作用域优先级 `CONVERSATION > PROJECT > GLOBAL`；注入时只取最高优先级的有效值，并在 `provenance` 标注来源。

演示至少覆盖：

- 低可信度新值被拒；
- 同可信度新值按时间胜出；
- 偏好更新与审计回放；
- 冲突历史可通过审计接口完整回放。

### 8.8 删除与审计

- 默认软删除：`status=DELETED`、`deletedAt` 置位；检索排除，审计保留。
- 管理端显式 `purge=true` 才允许物理删除；物理删除也写 `PURGE` 审计。
- 语义/情景/偏好的审计统一存 `memory_record` 的 `AUDIT` 行：
  - `memory_type` 区分 `SEMANTIC / EPISODIC / PREFERENCE`；
  - `memory_id` 指向当前记录（拒绝候选可为空，用 `candidate_id`）；
  - `action` 为 `INSERT / UPDATE / DELETE / REJECT / PURGE`。
- 审计查询按 `(memoryType, memoryId)` 返回完整变更链，并强制 `record_type='AUDIT'` 过滤，避免误扫业务行。
- 审计行 append-only；保留期清理也必须留下清理记录（一条 `PURGE` 审计，注明清理条数）。
- 偏好删除同样写审计；`user_preference` 行软删除或物理删除，审计保留在 `memory_record`。

### 8.9 失败与降级

- 读失败：返回空上下文，任务继续，记录降级日志。
- 工作记忆分区写失败：任务继续；分区可能缺失，合并时标注 `omittedPartitions`，任务结束仍可晋升。
- 合并失败/分区损坏：跳过损坏分区，返回可合并部分；全部不可读时返回空状态并告警。
- 短期记忆写失败：本轮继续；原文窗口与摘要降级为内存态，任务结束后尽力回写。
- 晋升/准入失败：不影响最终结果；候选与裁决写入审计或告警日志。
- 长期写入：当前值与审计同事务；失败返回 `FAILED`，不产生半条记录。
- 偏好写入：与审计同事务；失败返回 `FAILED`；读取失败返回空列表，不阻断装配。
- 并发：同一会话单任务；分区单写者；语义/偏好键冲突由唯一约束 + 版本检查兜底，冲突返回 `REJECTED_CONFLICT`。
- 反序列化失败/版本不兼容：工作/短期降级为"无记忆"，长期跳过该条并告警。

---

## 9. 存储契约

| 层 | 存储 | 键/表 | 生命周期 |
|---|---|---|---|
| 工作记忆分区 | Redis | `MEM:WORKING:{taskId}:{groupId}` | 24h，write 刷新 |
| 工作记忆终态 | Redis | `MEM:WORKING:{taskId}:__terminal__` | 24h，终态写入后不刷新 |
| 短期记忆 | Redis | `MEM:SESSION:{conversationId}` | 滑动 7d |
| 语义/情景/审计 | PostgreSQL | `memory_record`（单表） | 语义默认永久；情景可配保留期；审计按保留期清理 |
| 用户偏好 | PostgreSQL | `user_preference`（非向量） | 默认永久，可软删除 |
| 上下文窗口 | 无 | 内存 `ContextBundle` | 单次调用 |

### 9.1 Redis 键契约

- `MEM:WORKING:{taskId}:{groupId}`：`GroupPartition` JSON；TTL 由 `working.partition-ttl-hours` 控制。
- `MEM:WORKING:{taskId}:__terminal__`：终态分区 JSON（`status`、`outcome`、`updatedAt`）；TTL 同上。
- `MEM:SESSION:{conversationId}`：`SessionState` JSON；滑动 TTL 由 `session.ttl-hours` 控制。
- 旧 `CHAT:*` 只读迁移：首次读取时把最近 20 条导入 `recentMessages`，更早消息尽力摘要；迁移后不再写入。
- 旧 `CHECKPOINT:*` 只读兼容一个版本：读取时转换为一个合成分区，新写入统一走 `MEM:WORKING`。

### 9.2 PostgreSQL 表契约

#### memory_record（单表）

最小字段集（DDL 由实现决定）：

```text
memory_record {
  id BIGSERIAL PRIMARY KEY,
  record_type VARCHAR(16) NOT NULL,       -- SEMANTIC | EPISODIC | AUDIT
  memory_type VARCHAR(16),                -- AUDIT 行的目标类型：SEMANTIC | EPISODIC | PREFERENCE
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
  status VARCHAR(16) NOT NULL,            -- ACTIVE | DELETED | AUDIT（AUDIT 行用 action 区分 REJECT）
  version INT NOT NULL DEFAULT 1,
  valid_from TIMESTAMPTZ,
  updated_at TIMESTAMPTZ,
  deleted_at TIMESTAMPTZ,
  expires_at TIMESTAMPTZ,
  embedding vector(N),                    -- 审计/拒绝行可为空
  action VARCHAR(16),                     -- INSERT | UPDATE | DELETE | REJECT | PURGE
  memory_id BIGINT,                       -- AUDIT 行：目标记录 ID
  candidate_id VARCHAR(128),              -- AUDIT 行：拒绝候选 ID
  old_value TEXT,
  new_value TEXT,
  reason TEXT,
  actor VARCHAR(64),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
}
```

索引与约束：

- 唯一部分索引：`(scope, owner_key, memory_key) WHERE record_type='SEMANTIC' AND status='ACTIVE'`。
- 唯一部分索引：`(task_id) WHERE record_type='EPISODIC' AND status='ACTIVE'`。
- HNSW：`embedding vector_cosine_ops WHERE record_type IN ('SEMANTIC','EPISODIC') AND status='ACTIVE' AND embedding IS NOT NULL`。
- 查询索引：`(record_type, status, scope, updated_at)`。
- 审计索引：`(record_type, memory_type, memory_id, created_at) WHERE record_type='AUDIT'`；审计查询强制带 `record_type='AUDIT'`，避免误扫业务行。
- 语义/偏好写入时 `owner_key` 必须非空：`CONVERSATION` 用 `conversationId`；语义 `GLOBAL` 固定 `'global'`；偏好 `GLOBAL` 用 `userId` 或 `default-owner`。PostgreSQL 唯一索引把 NULL 视为互不相同，NULL 会破坏"同一键只有一个 ACTIVE"的约束。
- 审计 append-only：应用层只插入 `record_type='AUDIT'` 行；可选数据库触发器阻止 UPDATE/DELETE（保留期清理例外）。

#### user_preference（独立非向量表）

```text
user_preference {
  id BIGSERIAL PRIMARY KEY,
  scope VARCHAR(16) NOT NULL,             -- CONVERSATION | PROJECT | GLOBAL
  owner_key VARCHAR(128) NOT NULL,
  pref_key VARCHAR(128) NOT NULL,
  pref_value TEXT NOT NULL,
  confidence DOUBLE PRECISION,
  source VARCHAR(32) NOT NULL,            -- USER_EXPLICIT | USER_CONFIRMED
  evidence JSONB,
  version INT NOT NULL DEFAULT 1,
  status VARCHAR(16) NOT NULL,            -- ACTIVE | DELETED
  valid_from TIMESTAMPTZ,
  updated_at TIMESTAMPTZ,
  deleted_at TIMESTAMPTZ
}
```

索引与约束：

- 唯一部分索引：`(scope, owner_key, pref_key) WHERE status='ACTIVE'`。
- 查询索引：`(owner_key, status, scope, pref_key)`。
- **无 `embedding` 字段、无向量索引、不参与 `recall`。**

#### 旧表

- `research_memory` 保留只读一个版本；数据一次性迁入 `memory_record` 的 `EPISODIC` 行后不再写入。
- v1 的 `memory_semantic` / `memory_episodic` / `memory_audit` 三表方案废止，不创建。

---

## 10. 与现有实现的迁移边界

| 现有 | 新归属 |
|---|---|
| `ReActBaseAgent.injectDialogueHistory / injectLongTermMemory / saveDialogue` | 收敛到 `TaskMemoryCoordinator` + `ContextAssembler`；Agent 不再直接读写记忆 |
| `ConsolidatingChatMemory` | 改造为短期层内部实现：原文窗口（20 条）+ 滚动摘要并存；不再作为 Agent 可见的 `ChatMemory` |
| `TaskCheckpoint / TaskCheckpointStore` | 并入 `GroupPartition` + `merge`；续跑语义不变；旧 `CHECKPOINT:*` 只读兼容一个版本 |
| `ResearchMemoryService / ResearchMemoryStore` | 拆为 `LongTermMemoryService` + `MemoryRecordStore` + `PreferenceService` |
| `MemorySummarizer` | 保留为摘要端口实现，不对外暴露 |
| `RedisChatMemoryRepository` | 由 `SessionMemoryStore` 接管 `MEM:SESSION`；旧 `CHAT:*` 只读迁移 |

迁移契约：

- 旧 `research_memory` 数据一次性迁入 `memory_record`，以自然键幂等：`task_id = "legacy:" + id`，`record_type=EPISODIC`，`scope=GLOBAL`，`owner_key="global"`，`conversation_id` 保留原 `scope` 值，`source=LEGACY`。
- 旧 `CHECKPOINT:{conversationId}` 保留一个版本的只读兼容；新写入统一走 `MEM:WORKING:{taskId}:{groupId}`。
- 旧 `CHAT:*` 消息列表：首次读取时取最近 20 条导入 `SessionState.recentMessages`，更早消息尽力生成 `rollingSummary`；迁移失败则退化为"无历史"，不阻断启动。
- 偏好表无历史数据可迁；首次运行时为空。
- 迁移失败不阻断启动；记忆降级为"无历史"，记录告警。

---

## 11. 管理/演示 REST

仅在 `xtfcg.ai.memory.debug-api.enabled=true` 时注册：

| 方法/路径 | 用途 |
|---|---|
| `GET /api/memory/sessions/{conversationId}` | 查看短期会话状态、原文窗口、摘要与任务引用 |
| `GET /api/memory/tasks/{taskId}` | 查看合并后的 `TaskState` / `ResumeView` |
| `GET /api/memory/tasks/{taskId}/partitions` | 查看原始分区（调试单写者/合并） |
| `GET /api/memory/long-term?type=&scope=&key=&query=` | 查询语义/情景记忆（不含偏好） |
| `GET /api/memory/long-term/{type}/{id}/audit` | 查看变更历史 |
| `DELETE /api/memory/long-term/{type}/{id}` | 软删除；`purge=true` 物理删除 |
| `GET /api/memory/preferences?ownerKey=&scope=` | 查看用户偏好 |
| `DELETE /api/memory/preferences/{id}` | 软删除偏好；`purge=true` 物理删除 |
| `GET /api/memory/preferences/{id}/audit` | 查看偏好变更历史 |
| `POST /api/memory/demo/merge` | 输入一组分区，返回确定性合并结果与 `omittedPartitions` |
| `POST /api/memory/demo/promotion` | 输入一组候选（含偏好），返回逐条准入决定 |
| `POST /api/memory/demo/conflict` | 输入同键新旧值，返回裁决与审计链 |

契约：

- 调试接口默认关闭；生产环境不注册。
- 演示接口不依赖真实 LLM 调用，直接接收候选/分区，保证可重复。
- 删除接口必须带 `reason`，并写入审计。
- 偏好查询接口不得调用向量检索。

实现约定（Stage 7）：控制器为 `memory.admin.MemoryAdminController`，仅 `xtfcg.ai.memory.debug-api.enabled=true` 时注册；查询/删除走各层服务，演示接口只调用 `WorkingMemoryMerger` / `AdmissionService` / `SemanticConflictResolver`，不写库、不调用 LLM；冲突演示返回的审计条目 `persisted=false`，仅供演示。

---

## 12. 配置契约

| 配置 | 默认值 | 说明 |
|---|---|---|
| `xtfcg.ai.memory.working.partition-ttl-hours` | 24 | 工作记忆分区 TTL |
| `xtfcg.ai.memory.working.max-partitions` | 50 | 单任务分区数上限（防异常派发） |
| `xtfcg.ai.memory.working.max-tool-results` | 20 | 单任务保留的工具结果引用上限 |
| `xtfcg.ai.memory.working.max-facts` | 100 | 单任务事实上限 |
| `xtfcg.ai.memory.working.max-entities` | 50 | 单任务实体上限 |
| `xtfcg.ai.memory.working.summary-max-chars` | 2000 | 工作记忆合并后的滚动摘要上限 |
| `xtfcg.ai.memory.session.window-size` | 20 | 短期原文窗口条数（用户/助手消息各算一条） |
| `xtfcg.ai.memory.session.ttl-hours` | 168 | 会话状态滑动 TTL |
| `xtfcg.ai.memory.session.max-task-refs` | 10 | 会话内任务引用上限 |
| `xtfcg.ai.memory.session.summary-max-chars` | 2000 | 会话滚动摘要上限 |
| `xtfcg.ai.memory.session.overflow-max` | 40 | 摘要失败时原文 overflow 上限 |
| `xtfcg.ai.memory.context.token-budget` | 6000 | 默认上下文 token 预算 |
| `xtfcg.ai.memory.context.preference-max-items` | 30 | 固定偏好段最多注入条数 |
| `xtfcg.ai.memory.promotion.enabled` | true | 晋升总开关 |
| `xtfcg.ai.memory.promotion.semantic-min-confidence` | 0.8 | 语义记忆准入置信度 |
| `xtfcg.ai.memory.promotion.episodic-min-confidence` | 0.6 | 情景记忆准入置信度 |
| `xtfcg.ai.memory.promotion.preference-min-confidence` | 0.9 | 用户偏好准入置信度 |
| `xtfcg.ai.memory.long-term.recall-top-k` | 5 | 长期记忆召回条数 |
| `xtfcg.ai.memory.long-term.min-score` | 0.55 | 召回相似度下限 |
| `xtfcg.ai.memory.long-term.episodic-retention-days` | 180 | 情景记忆保留期 |
| `xtfcg.ai.memory.long-term.audit-retention-days` | 365 | 审计保留期 |
| `xtfcg.ai.memory.preference.enabled` | true | 用户偏好总开关（关闭时不读不写，固定段为空） |
| `xtfcg.ai.memory.preference.default-owner` | 空 | 单用户部署默认用 `default-owner` 兜底 GLOBAL 偏好归属；有值即用，未配置回退 `conversationId`（偏好仅本会话有效） |
| `xtfcg.ai.memory.debug-api.enabled` | false | 调试/演示接口开关 |

现有 `xtfcg.ai.memory.max-tokens / keep-tokens` 不再决定短期记忆结构；如保留，仅作为摘要适配器内部阈值。`min-summary-tokens / consolidate-enabled` 可继续作为摘要触发与开关配置。

---

## 13. 验收标准

| 需求 | 承接契约 | 验收方式 |
|---|---|---|
| 工作记忆：区分上下文窗口与记忆系统 | `ContextBundle` vs `TaskState` 分区 | 省略上下文区块不影响持久状态；重新装配可恢复 |
| 工作记忆：分区写入 | `GroupPartition` / `PartitionWrite` / 单写者契约 | 两个并行批各写各自分区，互不覆盖；同一分区并发写被 `seq` 拒绝；并行批内 `groupId` 两两不同（Planner 派发断言） |
| 工作记忆：确定性合并 | `merge` 全序规则 | 同一分区集合乱序合并结果一致；重复合并结果一致 |
| 工作记忆：真实压缩 | `TaskState` 结构化字段 + 分区摘要 | 超预算后仍有目标/约束/计划/待办/实体；原始工具输出转引用 |
| 工作记忆：可序列化、可恢复 | `GroupPartition` + `ResumeView` + `schemaVersion` | 分区序列化往返一致；中断后由分区合并续跑 |
| 对外恢复视图 | `ResumeView` vs 内部 `TaskSnapshot` | 对外 DTO/REST 只出现 `ResumeView`；`TaskSnapshot` 不出现在 `memory.api` / 管理 REST |
| 短期：原文窗口 + 摘要并存 | `SessionState.recentMessages` + `rollingSummary` | 20 条原文与摘要同时出现在装配结果；摘要不替代窗口 |
| 短期：摘要失败不丢消息 | overflow 契约 | 摘要器失败时消息仍在 overflow；下轮重试成功 |
| 短期：session/task 隔离、TTL、清理 | `MEM:SESSION` / `MEM:WORKING` + `cleanup` | 两任务互不污染；过期后读不到；清理计数 |
| 实体追踪 | `TaskState.entities` + 合并规则 | 跨子任务同 key 合并；无证据实体被拒；上限生效 |
| 长期：完整晋升演示 | `MemoryCandidate` + `AdmissionDecision` | 六类候选的接受/拒绝矩阵 |
| 长期：单表承载语义/情景/审计 | `memory_record` 单表 | 三类记录同表写入；唯一约束生效；无三张物理表 |
| 长期：准入机制 | 模型只产候选，规则层裁决 | 模型无写端口；拒绝候选有审计 |
| 长期：冲突裁决 + 变更历史 | 可信度 → 置信度 → 时间 → 审计 | 三种冲突场景演示；审计链可回放 |
| 长期：可删除、可审计 | 软删除/物理删除 + `AUDIT` 行 | 删除后检索不可见；审计链可查；审计查询强制 `record_type='AUDIT'` 且命中独立索引 |
| 偏好：独立非向量存储 | `user_preference` + `PreferenceService` | 表无 embedding；`recall` 不返回偏好 |
| 偏好：固定注入 | `USER_PREFERENCES` 区块 | 每次装配固定出现；预算紧张也不整体省略 |
| 偏好：准入与临时偏好 | `PREFERENCE_CONSENT` / `NOT_TEMPORARY` | 用户明确偏好接受；模型推断拒绝；临时偏好只留会话 |
| 降级 | 第 8.9 节 | 各存储故障时任务继续，记忆空结果/审计告警 |

---

## 14. 实施边界

实施状态（2026-11-02）：第 1-7 项已完成并提交；进度与提交号见 `docs/superpowers/STATUS.md`。

- [x] 1. `memory.api` 契约与 `TaskState / GroupPartition / PartitionWrite / SessionState / MemoryCandidate / UserPreference` 数据模型；
- [x] 2. 工作记忆：分区存储、单写者校验（含 Planner 批内 `groupId` 断言）、确定性合并、`ResumeView`、实体追踪；`TaskSnapshot` 仅内部缓存；
- [x] 3. 短期记忆：`SessionState` 存储、20 条原文窗口、滚动摘要并存、overflow 重试；
- [x] 4. 晋升：候选提取、准入规则（含偏好）、六类演示场景；
- [x] 5. 长期记忆：`memory_record` 单表、`user_preference` 表、冲突裁决、审计、删除；
- [x] 6. 上下文装配与 Agent 接线：固定段顺序、偏好注入、记忆栅栏、每次调用重装配；
- [x] 7. 调试 REST、演示接口与测试；旧类清理与偏好写入 `userId` 归属。

每步保持契约不变；如实现中发现契约需要调整，先改本文档再改代码。

---

## 15. 已确认决策（按建议执行）

以下 7 项已确认，备选方案暂不考虑：

| # | 决策 | 已确认方案 |
|---|---|---|
| 1 | `groupId` 分区粒度 | 每个写者一个分区：并行批共享 `batchId`，批内每个子任务派生独立 `groupId`，保证单写者。**Planner 派发时必须确保批内每个子任务独立 `groupId`，不得复用 `batchId`。** |
| 2 | 审计存储 | 审计与拒绝记录作为 `AUDIT` 行放在 `memory_record` 单表。**审计查询强制带 `record_type='AUDIT'` 过滤，避免误扫业务行；实现时给审计查询单独建索引。** |
| 3 | 偏好归属 `ownerKey` | 可选 `userId` 优先；否则 `conversationId`；单用户部署默认用 `default-owner` 兜底。 |
| 4 | 20 条的计量单位 | 20 条消息（用户/助手各一条，约 10 轮）。 |
| 5 | `TaskSnapshot` 定位 | 分区是唯一事实源；`TaskSnapshot` 仅作 `memory.working` 内部缓存，可丢弃/重建、不对外暴露；对外只提供 `ResumeView`。 |
| 6 | 偏好作用域 | 支持 `CONVERSATION / GLOBAL`；`PROJECT` 预留。 |
| 7 | 实体类型与上限 | 六类（PERSON/ORGANIZATION/PRODUCT/METRIC/TERM/OTHER），默认上限 50。 |
