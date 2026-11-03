# OrchestraResearch — 智能研究助手

多智能体协同的研究报告生成系统：接收用户研究任务，通过「规划 → 采集 → 分析 → 撰写 → 审核」五段式智能体链路自动产出报告，审核不通过自动返修，直到满足评审标准。内置 RAG 知识库（向量 + 全文双通道混合检索），支持私有知识文档导入与智能体检索引用。

## 架构

```mermaid
flowchart LR
    Client[Web / STOMP 客户端] -->|STOMP /bs-dialog-websocket<br/>/app/enhanced-dialog| WS[WebSocketController]
    WS --> Planner[PlannerNode<br/>ReAct 循环规划调度]
    Planner -->|子任务 1| R[ResearcherNode<br/>网络搜索 + 知识检索采集]
    Planner -->|子任务 2| A[AnalystNode<br/>结构化分析]
    Planner -->|子任务 3| W[WriterNode<br/>研究报告撰写]
    Planner -->|审核| V[ReviewerNode<br/>双模型评审 judge]
    V -->|不通过, 返修| Planner
    V -->|通过| Client

    R -->|RagTool| RAG[RAG 混合检索<br/>RRF 倒数排名融合]
    RAG --> PG[(pgvector :5433<br/>向量通道)]
    RAG --> ES[(Elasticsearch :9201<br/>全文通道)]
    R -->|SearchTool| NET[网络搜索 Tavily]
```

- **ReAct 循环**：PlannerNode 通过 `generateNext` 工具在规划循环中交错执行子 Agent（Researcher → Analyst → Writer → Reviewer），子任务产出作为中间结果注入后续上下文。
- **审核返修闭环**：ReviewerNode 对成稿评审（双模型 judge），不通过时携带意见回到 Planner 进入返修轮次，直至通过或达到轮次上限。
- **双模型**：`agent-model`（执行/采集/写作）+ `plan-model`（规划/评审），角色分离，可分别切换供应商。
- **统一短期记忆**：会话状态存 `MEM:SESSION:{conversationId}`，保留最近 20 条用户/助手原文，滚动摘要与原文并存；超预算摘要失败进有界 overflow，下轮重试。
- **统一长期记忆**：任务正常结束后经晋升/准入写入 `memory_record`（语义/情景/审计单表）；规划前按任务语义召回，命中注入记忆栅栏之后。旧 `research_memory` 首次启动一次性迁入 `EPISODIC` 行。
- **上下文装配**：每次 LLM 调用按固定顺序装配 `TASK → USER_PREFERENCES → RESUME_VIEW → WORKING_STATE → SESSION_SUMMARY → LONG_TERM_SEMANTIC → LONG_TERM_EPISODIC → RECENT_TURNS`；偏好固定注入，TASK 与偏好不因预算省略。

## 技术栈

| 组件 | 选型 | 说明 |
|---|---|---|
| 运行时 | Java 17 · Spring Boot 3.5.14 | spring-ai-alibaba BOM 1.1.2 |
| AI 框架 | spring-ai-alibaba（agent/graph）+ spring-ai-deepseek | OpenAI 兼容 ChatModel |
| 大模型 | 开发期 GLM-4.7-Flash（智谱，免费）；生产配置火山 ARK deepseek（注释待切换） | 见 application.yaml |
| 向量存储 | pgvector（Docker :5433） | 语义检索 + 语义去重（HNSW 索引） |
| 全文检索 | Elasticsearch 8.13.4（:9201） | 混合检索全文通道 |
| 会话记忆 | Redis（:6379, db=2） | 多轮对话上下文 |
| 嵌入模型 | 智谱 embedding-3（1024 维） | 知识文档向量化 |
| 数据库迁移 | Flyway 11.7.2 | 仅记忆表 `memory_record` / `user_preference` |
| 其他 | MyBatis-Plus · Hutool · STOMP WebSocket | — |

## 快速启动

### 1. 启动基础设施

```bash
# 一键启动 pgvector（:5433）+ Elasticsearch（:9201）
docker compose up -d
```

> 如已手动运行 Elasticsearch 8.13.4（监听 9201），可只起 pgvector：
> `docker compose up -d pgvector`
>
> 宿主端口 5433 而非 5432 的原因：本机原生 PostgreSQL 17 已占用 5432，容器避让映射。

### 2. 配置环境变量

| 变量 | 必填 | 默认值 | 说明 |
|---|---|---|---|
| `ZHIPU_API_KEY` | ✅ | — | 智谱开放平台 Key（开发期模型 + embedding 共用） |
| `AGENT_API_KEY` | 生产 | — | 火山 ARK Key（切换生产模型配置时使用） |
| `TAVILY_API_KEY` | 可选 | 空 | 网络搜索；未配置时 SearchTool 自动跳过 |
| `DB_USERNAME` / `DB_PASSWORD` | 可选 | `postgres` / `password` | pgvector 连接凭据（与 compose 一致） |

### 3. 运行

```bash
mvn spring-boot:run
# 或 mvnw spring-boot:run（Windows）
```

应用监听 `http://localhost:8090`。启动时 Flyway 自动执行 `db/migration`（当前仅记忆表）；已有库从 0 基线接入，V1 使用 `IF NOT EXISTS` 幂等执行。

### 4. 验证

```bash
# 知识库混合检索（双通道 RRF 融合）
curl "http://localhost:8090/knowledge/search?q=rag&topK=3"

# 上传知识文档（docx/txt/md，≤20MB），触发导入流水线
curl -X POST http://localhost:8090/knowledge/upload -F "file=@你的文档.docx"

# 测试
mvn test   # 各阶段定向测试；记忆模块 Stage 1-7 见 docs/superpowers/plans/

# 查看记忆表 schema 版本（容器名以 docker ps 为准，compose 默认为 orchestra-pgvector）
docker exec <pgvector容器名> psql -U postgres -d knowledge_db \
  -c "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;"
```

## 核心模块

```
src/main/java/com/xtfcg/orchestraresearch/
├── agent/          # 智能体
│   ├── node/       # PlannerNode(ReAct) · ResearcherNode(采集) · AnalystNode(分析)
│   │               # WriterNode(撰写) · ReviewerNode(审核)
│   ├── flow/       # 工作流编排
│   └── prompt/     # 提示词模板
├── rag/            # 知识库（按职责分包）
│   ├── config/     # RagProperties、VectorStoreConfig（线程池/嵌入配置）
│   ├── document/   # 文档解析（docx/txt/md）与分块（800/100 字符）
│   ├── embedding/  # 智谱 embedding-3 调用（批量、重试）
│   ├── ingest/     # 导入编排：指纹去重 → 解析 → 分块 → 嵌入 → 语义去重 → 双写入库
│   ├── retrieval/  # 混合检索：向量 + 全文 RRF 融合、通道级降级
│   └── store/      # PgVectorRepository（向量）、EsDocumentStore（全文写入）
├── tool/           # 智能体工具：SearchTool(网络) · RagTool(知识检索) · ReportTool
├── memory/         # 记忆模块：api / config / working / shortterm / longterm / promotion
│                   # context / lifecycle / storage（短期窗口、长期记忆、上下文装配、旧键迁移）
├── message/        # 消息模型
└── controller/     # WebSocketController(对话) · KnowledgeController(知识库) · ContentController(文件)
```

## RAG 知识库

**导入流水线**（内置 `knowledge-base/` 与用户上传共用）：SHA-256 指纹去重 → 文档解析（docx 走 POI；txt/md 严格按 UTF-8 解，非 UTF-8 回退 GBK，避免中文 Windows 的 GBK 文档静默乱码入库）→ 800/100 字符分块 → embedding-3 批量嵌入 → 语义去重（余弦 ≥ 0.92 跳过）→ pgvector 入库 + ES 异步同步（**先按指纹清旧块再写本次分块**，与 pgvector 的 deleteByHash 对齐，避免重导后残留幽灵文档）。

**混合检索**：query 嵌入 → pgvector 向量通道（SQL 侧 min-score 过滤）→ ES 全文通道（multiMatch title+content）→ **RRF 融合**（k=60，score=Σ 1/(k+rank)）→ 内容归一化跨通道去重 → 截断 topK。

**降级策略**：任一通道不可用（ES 宕机 / pgvector 未起 / 嵌入失败）只降级不阻断——单通道退化为该通道直接排序，研究员采集流程不受影响。ES 写入失败不影响导入成功（数据仍可被向量通道检索）。

**检索层评测**（`benchmark/benchmark_questions.json` 18 题 × 5 类题型，`benchmark/run_benchmark.py` 一键复跑，`benchmark/benchmark_result.md` 结果）：

| 策略 | Recall@3 | Recall@5 |
|---|---|---|
| hybrid（RRF 融合） | 100% | 100% |
| vector（纯向量） | 94% | 100% |
| es（纯全文） | 100% | 100% |

融合通道补位单通道缺陷的实证：向量通道唯一掉队题 C2（"混合检索的融合方式"）仅 top-5 命中，ES 关键词通道将其拉回 top-3，混合检索 18/18 全命中；3 道交叉题（跨 2 文档）三策略均双文档命中。

## 主动停止（任务取消）

任务运行中客户端可发送停止请求（对应前端"停止"按钮）：向 `/app/enhanced-cancel` 发送任意 body（复用同一 WebSocket 连接与 sessionId）即可。回执与收尾均走既有 `status`/`end` 通道：受理后先推「已收到停止请求，正在停止当前任务…」，任务实际停止时推「任务已取消」+ end（`任务流程结束` 哨兵不变）。

实现为**协作式取消**（不中断工作线程）：ReAct 循环每轮边界 + 流式订阅每 100ms 轮询取消标记，置位即 `dispose()` 断开 HTTP 流并抛 `TaskCancelledException`（`BaseAgent.solveTask` 放行不吞，顶层按取消收尾）。

- 取消边界：流式路径（默认全链路 `stream: true`）毫秒级中断；个别非流式调用（如 Reviewer 审核）不可中断，取消在其返回后生效（有界延迟）。
- 取消语义：不落 Redis 记忆（半途结果不污染对话历史）、不保存半成品报告（Writer 取消发生在落盘前）、并行采集批不再派发新任务。
- 断线即取消：WebSocket 连接断开时（`SessionDisconnectEvent`）自动请求取消该会话在跑的任务——客户端已不在，跑完也无人接收结果，继续跑只是烧 token。
- 竞态收尾：取消恰在任务自然结束时抵达 → 仍按取消收尾，不推送 result。
- 冒烟：`python ws_cancel_smoke.py "研究任务" [等待秒数]`（配套 `ws_memory_smoke.py` 同款手写 STOMP 帧客户端）。

## 任务断点续跑（"继续执行任务"）

任务被中断（LLM 网关 5xx、断线取消、进程重启）后，客户端发"继续执行任务"一类追问可**接续未完成的子任务**，而不是被当成全新任务从零规划：

- **断点写入**（`MEM:WORKING:{taskId}:{groupId}`，TTL `working.partition-ttl-hours` 默认 24h）：Planner 每个子任务先写 `PENDING` 计划项，执行后写 `DONE/FAILED/CANCELLED` 与工具结果摘要；任务正常结束写终态分区，取消/失败保留分区供续跑。
- **续跑注入**：新任务开始时由 `TaskMemoryCoordinator.begin` 读取 `SessionState.unfinishedTaskId`，`WorkingMemoryService.restore` 派生 `ResumeView`，经 `ContextAssembler` 注入到记忆栅栏之后；是否接续由模型按用户消息语义决定，已完成子任务不重跑。旧 `CHECKPOINT:{conversationId}` 由 `LegacyCheckpointBridge` 只读兼容一个版本。
- **5xx 退避重试**：网关瞬时错误（500/502/503/504/Internal Server Error…）与限流共用退避路径但上限更小——1 次初始 + `xtfcg.ai.llm.retry.transient-max-attempts`（默认 2）次重试；限流仍为 6 次尝试。4xx/参数类错误不重试（避免掩盖真实故障）。
- **关闭/降级**：Redis 故障时分区读写自动降级，不影响任务本身；旧 `CHECKPOINT` 兼容读取受 `xtfcg.ai.checkpoint.enabled` 控制。
- **局限**：分区摘要的单个子任务结果截断保存（500 字/条）；分区 TTL 过期或任务正常收尾后不再作为续跑来源。

## 记忆模块（三层）

```
长期记忆（pgvector memory_record + user_preference，跨会话）
  ↑ 任务成功晋升/准入                ↓ 规划前召回注入
短期记忆（Redis MEM:SESSION:*，会话内）
  ↑ 每轮存 [用户输入, 最终结果]      ↓ 任务开始时装配到记忆栅栏之后
工作记忆（Redis MEM:WORKING:*，当前任务分区）
```

**短期记忆**（`memory.shortterm`）：`MEM:SESSION:{conversationId}` 保存 `recentMessages`（20 条）、`rollingSummary`、`overflowMessages` 与 `taskRefs`；`SessionWindowReducer` 只决定淘汰哪些原文，`SessionSummaryConsolidator` 合并摘要，失败不丢消息。旧 `CHAT:*` 首次读取时由 `LegacySessionMigrator` 迁移用户/助手原文。

**长期记忆**（`memory.longterm` + `memory.storage`）：`memory_record` 单表承载语义/情景/审计，`user_preference` 非向量表承载偏好；`SemanticConflictResolver` 按来源可信度 → 置信度 → 观察时间裁决；成功任务由 `DefaultTaskMemoryCoordinator` 消费 `PromotionService` 的 accepted 候选，拒绝候选写 `REJECT` 审计。旧 `research_memory` 迁入 `task_id='legacy:{id}'` 的 `EPISODIC` 行。召回在 SQL 侧过滤 `expires_at`（过期记录不返回），`record_type` 使用枚举字面量以稳定命中 HNSW 部分索引；pgvector ≥ 0.8 时按事务开启 `hnsw.iterative_scan = strict_order`，降低 `scope`/`min-score` 过滤导致的召回不足。

**记忆表 schema（Flyway）**：`memory_record` / `user_preference` 由 `db/migration/V1__memory_schema.sql` 创建，版本记录在 `flyway_schema_history`；应用启动只做表存在性健康检查，不再运行时建表。已有库通过 `baseline-on-migrate=true`（`baseline-version=0`）接入；迁移失败只告警、应用继续启动，表不存在时相关 Store 降级。RAG 三张表仍由 `PgVectorRepository` 运行时维护。

**上下文装配**（`memory.context` + `memory.lifecycle`）：`TaskMemoryCoordinator` 负责 `begin/onStepStarted/onStepCompleted/onTaskFinished/onTaskCancelled`；`ContextAssembler` 只读装配区块，`MemoryContextRenderer` 把除 TASK 外的区块渲染成一条 SystemMessage，放在记忆栅栏之后；每次 LLM 调用前原位刷新。

**调试/演示 REST**（`xtfcg.ai.memory.debug-api.enabled=true`，默认关闭）：`/api/memory/sessions`、`/tasks`、`/long-term`、`/preferences` 提供会话/任务/分区/长期记忆/偏好的查询、审计与删除；`/api/memory/demo/{merge,promotion,conflict}` 为纯内存、确定性演示，不写库、不调用 LLM。

## 已知约束

- **ES 索引名 `knowledge`**（`xtfcg.rag.index-name`）：查询与写入共用，勿单独修改一侧；索引不存在时写入侧自动创建。
- **导入任务注册表为内存态**：任务状态接口在进程重启后仅能查到 pgvector 持久记录（PENDING/FAILED 残留会在下次启动自动重导）。
- **Redis 依赖**：短期记忆（键 `MEM:SESSION:{conversationId}`，用户轮次粒度，存用户输入+最终结果）与工作记忆分区（`MEM:WORKING:*`）需要 Redis 在线；未启动时记忆退化为空，任务继续。记忆仅在入口 Agent（Planner）读写，子 Agent 不落记忆，避免子任务污染对话历史。压缩触发的摘要走 plan-model（一次额外 LLM 调用，仅超预算时发生）。
- **长期记忆 schema 由 Flyway 管理**：`memory_record` / `user_preference` 由 `db/migration/V1__memory_schema.sql` 创建，`flyway_schema_history` 记录版本；已有库从 0 基线接入，重复启动为 no-op。迁移失败只告警、应用继续启动；表不存在时 Store 健康检查失败，长期记忆"不写不读"，短期/工作记忆不受影响。V1 的 `embedding` 固定 1024 维，变更维度必须新增迁移；RAG 三张表仍由 `PgVectorRepository` 运行时维护。
- **pgvector 版本**：召回在 pgvector ≥ 0.8 时启用 `hnsw.iterative_scan = strict_order`；低版本自动跳过该优化，召回仍可用。情景记忆与审计按 `long-term.episodic-retention-days` / `audit-retention-days` 清理，清理动作写 `PURGE` 审计。旧 `research_memory` 只读迁移一个版本，新写入只走 `memory_record`。
- **过期语义仅作用于召回**：`recall` 过滤 `expires_at`，管理查询 `query` 仍按 `ACTIVE` 返回；当前服务没有写入 `expiresAt` 的业务入口，该列供手工/未来场景使用。
- **conversationId 由客户端提供**：入站消息体可带 `conversationId`（如 `{"type":"client","text":"研究任务","conversationId":"tab-abc123"}`，允许字母/数字/下划线/连字符、长度 ≤128），它决定记忆键——**同一个 ID 跨多次连接复用同一份记忆**（刷新页面不丢对话），不传或非法时回退到本次 WebSocket 连接 ID（即改动前的行为，老客户端不受影响）。建议一个标签页一个 ID 并存 sessionStorage：两个标签页共用一个 ID 会并发写同一个记忆键、互相覆盖。
- **userId 可选**：入站消息可带 `{"userId":"user-1"}`（字母/数字/下划线/连字符、≤128）；非法或未传按无 userId 处理。GLOBAL 偏好的读取与写入归属都优先 `userId`，否则 `default-owner`，未配置回退 `conversationId`。
- **端口占用**：5432 为本机原生 PG17，pgvector 容器固定映射 5433。
