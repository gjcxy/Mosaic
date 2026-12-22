# OrchestraResearch — 智能研究助手

多智能体协同的研究报告生成系统：接收用户研究任务，通过「规划 → 采集 → 分析 → 撰写 → 审核」五段式智能体链路自动产出报告，审核不通过自动返修，直到满足评审标准。内置 RAG 知识库（向量 + 全文双通道混合检索），支持私有知识文档导入与智能体检索引用。

> 全链路问题核查与修复计划：`docs/superpowers/2026-11-16-repair-plan.md`
>
> 架构解析（可视化）：`docs/index.html`

## 架构

```mermaid
flowchart LR
    Client[Web / STOMP 客户端] -->|STOMP /bs-dialog-websocket<br/>/app/enhanced-dialog| WS[WebSocketController]
    WS --> Planner[PlannerNode<br/>ReAct 循环规划调度]
    Planner -->|子任务 1| R[ResearcherNode<br/>网络搜索 + 知识检索采集]
    Planner -->|子任务 2| A[AnalystNode<br/>结构化分析]
    Planner -->|子任务 3| W[WriterNode<br/>研究报告撰写]
    Planner -->|审核| V[ReviewerNode<br/>机器评估 + 结构化判定]
    V -->|不通过, 返修| Planner
    V -->|通过| Client

    R -->|RagTool| RAG[RAG 混合检索<br/>RRF 倒数排名融合]
    RAG --> PG[(pgvector :5433<br/>向量通道)]
    RAG --> ES[(Elasticsearch :9201<br/>全文通道)]
    R -->|SearchTool| NET[网络搜索 Tavily]
```

- **LLM 网关**：`chatClient` / `planChatClient` 绑定 `GatewayChatModel`，按角色走「主模型 → 备用模型」候选链，统一重试、熔断、降级与 Langfuse 观测（详见下文）。
- **ReAct 循环**：PlannerNode 通过 `generateNext` 工具在规划循环中交错执行子 Agent（Researcher → Analyst → Writer → Reviewer），子任务产出作为中间结果注入后续上下文。
- **采集覆盖度**：ResearcherNode 维护已覆盖的网络搜索方向；`searchWeb` 的重复 query（相似度 ≥0.8）不调用真实搜索，直接提示模型换方向，状态栏展示已覆盖方向。
- **审核返修闭环**：ReviewerNode 对成稿评审（机器评估 + 结构化判定，均走 plan-model；结构化判定静默流式聚合，绕开非流式 180s 硬切），不通过时输出 `revision_items`（must_keep / must_change）并携带意见回到 Planner 进入返修轮次，直至通过或达到轮次上限（`xtfcg.ai.revision.max-rounds`，默认 2）；Writer 门禁格式返工不计入返修轮次，由独立的 `xtfcg.ai.revision.max-contract-retries`（默认 2）限制，另有 writerAgent 派发安全上限 `(1+max-rounds)*(1+max-contract-retries)`。
- **结构化返修项**：Planner 在审核失败后的 writer 子任务末尾追加 `REVISION_ITEMS:` 块（Reviewer 的 `revision_items` 原样传递）；Writer 门禁逐条机械校验 must_keep 的 `evidence_table` / `required_sections` / `source_links`，未知 target 仅告警；缺少该块时按旧逻辑兼容。
- **双模型**：`agent-model`（执行/采集/写作）+ `plan-model`（规划/评审），角色分离，可分别切换供应商。
- **统一短期记忆**：会话状态存 `MEM:SESSION:{conversationId}`，保留最近 20 条用户/助手原文，滚动摘要与原文并存；超预算摘要失败进有界 overflow，下轮重试。
- **统一长期记忆**：任务正常结束后经晋升/准入写入 `memory_record`（语义/情景/审计单表）；规划前按任务语义召回，命中注入记忆栅栏之后。旧 `research_memory` 首次启动一次性迁入 `EPISODIC` 行。
- **上下文装配**：每次 LLM 调用按固定顺序装配 `TASK → USER_PREFERENCES → RESUME_VIEW → WORKING_STATE → SESSION_SUMMARY → LONG_TERM_SEMANTIC → LONG_TERM_EPISODIC → RECENT_TURNS`；偏好固定注入，TASK 与偏好不因预算省略。
- **截断与交付完整性**：生成类 Agent 检测 `finish_reason=length`——Writer/Reviewer 截断直接失败，Analyst 保留部分结果并标注未完成；Reviewer 前置 `ReportCompletenessChecker`（HTML 闭合、必需章节、长度），Planner 收尾再校验报告文件，不完整拒绝一次，仍坚持则按 `FAILED` 收尾且不晋升长期记忆。
- **Planner 摘要视野**：每个子任务生成 `summary`，Reviewer 的 `passed`、分数与前 2 条返修建议直接进入 Planner 上下文；状态行展示 200 字符，不再用 20/400 字节截断。
- **上下文与 token 预算**：ReAct 历史超过 `xtfcg.ai.react.history-token-budget`（默认 12000）时先压缩最旧观察（保留 action 参数，保留最近 `keep-recent-steps` 步原文），仍超预算再压缩旧 assistant 消息的 `current_state.thinking/memory`（保留 80/120 字并加标记）；SearchTool 限制结果条数与正文长度，RagTool 限制 topK。
- **分章节写作**：`xtfcg.ai.writer.sectioned-enabled=true` 时先生成大纲、再逐章生成 HTML 片段并拼进统一模板；任一章截断/失败不落盘残缺报告。默认关闭。
- **业务缓存**：RAG 检索结果 / Embedding 内容 / Tavily 搜索三级业务缓存（Redis 前缀 `CACHE:`）；总开关 `xtfcg.cache.enabled` 默认 `false`（`XTFCG_CACHE_ENABLED=true` 开启）；知识库导入/ES 同步/标签回填递增 `CACHE:KB:VERSION` 失效 RAG 缓存；`/knowledge/benchmark` 通过 `CacheBypass` 旁路。
- **Prompt 前缀布局**：动态记忆块放在 ReAct 历史之后、当前状态之前（内容不变不移动），Writer 分章模板稳定字段在前；便于模型平台命中输入前缀缓存。
- **Token 观测与成本基线**：网关按候选 attempt 记录 input/output，指标 `llm.gateway.tokens`；任务收尾日志输出调用次数、总 token、分角色（main-agent / plan-agent）input/output token 与外部调用计数（`ragSearch / tavilyQuery / embeddingCall / embeddingTexts`）；缓存指标 `cache.gets / cache.puts / cache.get.latency`。

## 技术栈

| 组件 | 选型 | 说明 |
|---|---|---|
| 运行时 | Java 17 · Spring Boot 3.5.14 | spring-ai-alibaba BOM 1.1.2 |
| AI 框架 | spring-ai-alibaba（agent/graph）+ spring-ai-deepseek | OpenAI 兼容 ChatModel |
| 大模型 | 开发期按 `application.yaml` 配置（当前执行/规划走百炼兼容端点，额度不足时切备用模型）；生产 ARK 配置注释保留 | 见 application.yaml |
| 向量存储 | pgvector（Docker :5433） | 语义检索 + 语义去重（HNSW 索引） |
| 全文检索 | Elasticsearch 8.13.4（:9201） | 混合检索全文通道 |
| 会话记忆 | Redis（:6379, db=2） | 多轮对话上下文 |
| 嵌入模型 | qwen3.7-text-embedding-flash（1024 维，百炼兼容） | 知识文档向量化 |
| 数据库迁移 | Flyway 11.7.2 | 仅记忆表 `memory_record` / `user_preference` |
| 可观测 | Actuator · Micrometer · OpenTelemetry OTLP | 指标与健康检查；trace/generation 上报 Langfuse |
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
| `DASH_SCOPE_API_KEY` | ✅ | — | 阿里云百炼 Key（执行/规划模型、embedding 与备用候选；变量名带下划线） |
| `ZHIPU_API_KEY` | 可选 | 空 | 智谱开放平台 Key：仅在切回智谱执行模型时需要 |
| `AGENT_API_KEY` | 可选 | 空 | 火山 ARK Key：仅注释中的生产配置使用，开发期不引用 |
| `TAVILY_API_KEY` | 可选 | 空 | 网络搜索；未配置时 SearchTool 自动跳过 |
| `DB_USERNAME` / `DB_PASSWORD` | 可选 | `postgres` / `password` | pgvector 连接凭据（与 compose 一致） |
| `LLM_GATEWAY_ENABLED` | 可选 | `true` | LLM 网关开关；`false` 为 kill switch |
| `XTFCG_CACHE_ENABLED` | 可选 | `false` | 业务缓存总开关（对应 `xtfcg.cache.enabled`）；`false` 一键回退直通 |
| `LANGFUSE_HOST` / `LANGFUSE_PUBLIC_KEY` / `LANGFUSE_KEY` | 可选 | — | Langfuse 追踪；缺任一 key 时 exporter 关闭，应用照常启动 |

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
# domain/docType 可选；未传默认 general/upload，不进入 ai_industry 生产域
curl -X POST http://localhost:8090/knowledge/upload \
  -F "file=@你的文档.docx" -F "domain=ai_industry" -F "docType=report"

# 健康检查（含 LLM 熔断状态：UP / DEGRADED / DOWN）
curl http://localhost:8090/actuator/health

# 测试
mvn test   # 各阶段定向测试；记忆模块 Stage 1-7 见 docs/superpowers/plans/
           # 全链路修复阶段测试见 docs/superpowers/2026-11-16-repair-plan.md

# 查看记忆表 schema 版本（容器名以 docker ps 为准，compose 默认为 orchestra-pgvector）
docker exec <pgvector容器名> psql -U postgres -d knowledge_db \
  -c "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;"
```

## 核心模块

```
src/main/java/com/xtfcg/orchestraresearch/
├── agent/          # 智能体
│   ├── node/       # PlannerNode(ReAct) · ResearcherNode(采集) · AnalystNode(分析)
│   │               # WriterNode(撰写，可选分章节) · ReviewerNode(审核)
│   ├── review/     # ReportCompletenessChecker · HtmlReportTextExtractor · ReportProperties
│   ├── flow/       # 工作流编排
│   └── prompt/     # 提示词模板
├── rag/            # 知识库（按职责分包）
│   ├── config/     # RagProperties、VectorStoreConfig（线程池/嵌入配置）
│   ├── document/   # 文档解析（docx/txt/md）与分块（800/100 字符）
│   ├── embedding/  # qwen3.7-text-embedding-flash 调用（批量、重试）
│   ├── ingest/     # 导入编排：指纹去重 → 解析 → 分块 → 嵌入 → 语义去重 → 双写入库
│   ├── retrieval/  # 混合检索：向量 + 全文 RRF 融合、通道级降级
│   └── store/      # PgVectorRepository（向量）、EsDocumentStore（全文写入）
├── tool/           # 智能体工具：SearchTool(网络) · RagTool(知识检索) · ReportTool
├── cache/          # 业务缓存：CacheService / CacheKeys / CacheMetrics / CacheProperties / CacheBypass
├── observability/  # 外部调用计数 ExternalCallCounter（RAG / Tavily / Embedding）
├── memory/         # 记忆模块：api / config / working / shortterm / longterm / promotion
│                   # context / lifecycle / storage（短期窗口、长期记忆、上下文装配、旧键迁移）
├── llm/            # LLM 接缝与网关：角色路由、重试、熔断、降级、Langfuse 观测、token 计量
├── message/        # 消息模型
└── controller/     # WebSocketController(对话) · KnowledgeController(知识库) · ContentController(文件)
```

## RAG 知识库

**导入流水线**（内置 `knowledge-base/` 与用户上传共用）：SHA-256 指纹去重 → 文档解析（docx 走 POI；txt/md 严格按 UTF-8 解，非 UTF-8 回退 GBK，避免中文 Windows 的 GBK 文档静默乱码入库）→ 800/100 字符分块 → qwen3.7-text-embedding-flash 批量嵌入 → 语义去重（余弦 ≥ 0.92 跳过）→ pgvector 入库 + ES 异步同步（**先按指纹清旧块再写本次分块**，与 pgvector 的 deleteByHash 对齐，避免重导后残留幽灵文档）。

**分块策略**：`xtfcg.rag.chunking.structured-enabled` 默认 `false`；开启后按 Markdown 标题/代码块/表格递归分块，块携带 `heading` 标题路径并参与嵌入（`heading-in-embedding`），关闭时保持原句级贪心分块。P1-2 A/B 结论与复跑方式见 `docs/superpowers/P1_2_CHUNKING.md`。

**混合检索**：query 嵌入 → pgvector 向量通道（SQL 侧 min-score 过滤）→ ES 全文通道（multiMatch title+content+heading）→ **RRF 融合**（k=60，score=Σ 1/(k+rank)）→ 内容归一化跨通道去重 → **rerank 精排**（`gte-rerank-v2`，取 top-20 候选重排后截断 topK，当前默认开启；异常/超时回退 RRF 顺序）→ 截断 topK；命中块透出 `heading` 章节路径。P2-1 的 k=40/60/80 网格见 `docs/superpowers/P2_1_RRF_K.md`，默认保持 k=60；rerank 120 题复测见 `docs/superpowers/P1_3_RERANK_120.md`。

**文档标签与生产过滤**：`knowledge_chunks` / `knowledge_import_record` / ES 增加 `domain` / `doc_type`；内置标签来自 `knowledge-base/metadata.yaml`，上传可选 `domain` / `docType`（默认 `general/upload`）。生产检索（RagTool、`/knowledge/search`）按 `xtfcg.rag.retrieval.domain=ai_industry` 过滤；`/knowledge/benchmark` 默认不过滤，保持评测可比。

**降级策略**：任一通道不可用（ES 宕机 / pgvector 未起 / 嵌入失败）只降级不阻断——单通道退化为该通道直接排序，研究员采集流程不受影响。ES 写入失败不影响导入成功（数据仍可被向量通道检索）。

**检索层评测**（`benchmark/benchmark_questions.json` 120 题 × 5 类题型 + 4 类难例，块级 gold；覆盖 29 篇内置文档 / 运行库 30 篇 36 块，`vector-min-score=0.35`；`benchmark/run_benchmark.py` 一键复跑，`benchmark/benchmark_result.md` 结果）：

| 策略 | Recall@3 | Recall@5 | Precision@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| hybrid + rerank（**当前默认**） | 99.2% | 100.0% | 38.6% | 0.916 | 0.932 |
| hybrid（rerank 关闭基线） | 96.7% | 99.2% | 36.9% | 0.901 | 0.912 |
| rewrite（强制改写，评测用） | 97.5% | 98.3% | 37.5% | 0.891 | 0.908 |
| vector（纯向量） | 96.7% | 96.7% | 37.5% | 0.886 | 0.891 |
| es（纯全文） | 94.2% | 95.8% | 36.1% | 0.893 | 0.885 |

块级 gold 下 hybrid + rerank 的 R@3 / R@5 / MRR / NDCG 均为最高；rerank 相比关闭基线 R@3 +2.5pp、NDCG +0.020，代价是 P50 延迟约 +190ms（120 题 hybrid 逐题 P50 184ms → 374ms，异常自动回退 RRF）。`benchmark/benchmark_result.md` 为 rerank 关闭基线；rerank A/B 明细见 `docs/superpowers/P1_3_RERANK_120.md` 与 `benchmark/p1_3/rerank_{off,on}_120_result.*`。rewrite 为评测专用强制改写（生产默认关闭）；历史 P0-1/P2-1 文档对应扩容前的 52 题基线，RRF k 网格见 `docs/superpowers/P2_1_RRF_K.md`。

## 主动停止（任务取消）

任务运行中客户端可发送停止请求（对应前端"停止"按钮）：向 `/app/enhanced-cancel` 发送任意 body（复用同一 WebSocket 连接与 sessionId）即可。回执与收尾均走既有 `status`/`end` 通道：受理后先推「已收到停止请求，正在停止当前任务…」，任务实际停止时推「任务已取消」+ end（`任务流程结束` 哨兵不变）。

实现为**协作式取消**（不中断工作线程）：ReAct 循环每轮边界 + 流式订阅每 100ms 轮询取消标记，置位即 `dispose()` 断开 HTTP 流并抛 `TaskCancelledException`（`BaseAgent.solveTask` 放行不吞，顶层按取消收尾）。

- 取消边界：流式路径（默认全链路 `stream: true`）毫秒级中断；机器评估等非流式调用不可中断，取消在其返回后生效（有界延迟）。Reviewer 结构化判定已改静默流式聚合，可毫秒级中断。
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

## 业务缓存与成本优化

- **总开关**：`xtfcg.cache.enabled` 默认 `false`（环境变量 `XTFCG_CACHE_ENABLED=true` 开启）；关闭时全部走直通，一键回退。Redis 异常 fail-open（限频 WARN，按 miss 直通），不影响任务。
- **缓存域**（`xtfcg.cache.*`，TTL 可按域配置）：
  - **RAG 检索结果** `CACHE:RAG:v1:<sha256>`（默认 24h）：key = 归一化 query + topK + filter(domain/docType) + 检索配置指纹 + `CACHE:KB:VERSION`；仅非降级且非空结果写入。
  - **Embedding 内容** `CACHE:EMB:v1:<sha256>`（默认 7d）：key 含文本 + model + dimensions；向量 Base64 存储，坏值/维度不符按 miss 重算。
  - **Tavily 搜索结果** `CACHE:SEARCH:v1:<sha256>`（默认 6h）：按 effectiveQueries + maxResults + contentBytes；失败/空/部分失败不写。
  - **Query 改写** `CACHE:REWRITE:v1:<sha256>`（默认关闭）。
- **失效与一致性**：知识库导入成功、ES 同步完成、标签回填时 `INCR CACHE:KB:VERSION`，RAG 结果换 key 自动失效；旧 key 由 TTL 过期，不做全键扫描删除；值 JSON 带 schema 校验与 64KB 上限；key 不含原始 query。
- **评测旁路**：`/knowledge/benchmark` 通过 `CacheBypass` 线程级旁路，始终实时检索，避免缓存影响评测与延迟数据。
- **Prompt 前缀布局**：动态记忆块置于 ReAct 历史之后、当前状态之前（内容未变化不移动）；Writer 分章模板按 `title → outline → task → heading → focus` 排序，稳定前缀在前。
- **验证记录**：`benchmark/cache_baseline/phase5_validation_2026-12-23.md`、`benchmark/cache_baseline/phase6_cache_validation_2026-12-23.md`。

## LLM 网关

`LlmProvider` 接缝后挂一层进程内网关：`AiConfig`、Agent、提示词均不感知，所有 `ChatClient` 调用自动经过统一策略。

- **开关**：`xtfcg.ai.gateway.enabled`（默认 `true`，`LLM_GATEWAY_ENABLED=false` 一键回退 `DefaultLlmProvider`）。调用点已不自行重试，关闭网关即失去重试/熔断保护。
- **角色与候选**：`main-agent`（执行/采集/写作）、`plan-agent`（规划/评审）。`primary` 复用 `agent-model` / `plan-model`；备用候选在 `xtfcg.ai.gateway.roles.*` 中配置（当前均走百炼：main-agent `qwen3.7-flash` / 备用 `qwen-flash`；plan-agent `qwen4-35b-a3b` / 备用 `deepseek-v4.1-flash-1214`），缺 `DASH_SCOPE_API_KEY` 时告警跳过，不阻断启动。
- **错误分类与重试**：优先级 `CANCELLED → TIMEOUT → RATE_LIMIT → TRANSIENT → AUTH → BAD_REQUEST → UNKNOWN`；429 最多 6 次尝试、5xx/超时 3 次、未知 2 次，4xx/取消/闸门超时不重试。退避 1s→2s→4s…封顶 20s，带抖动，优先 `Retry-After`；按 `(角色, 候选)` 令牌桶限制重试预算（默认 60 次/分钟）。
- **熔断**：每个 `(角色, 候选)` 独立滑动窗口（默认 20 次、至少 5 次、失败率 ≥ 50%），打开 30s 后半开放 1 个试探请求；取消、参数错误、闸门超时不计失败。
- **降级**：重试耗尽 / 熔断 / 鉴权失败 → 下一候选；全部失败按角色终结降级 `FAIL`（抛 `LlmGatewayException`）或 `EMPTY`（空响应）。取消与闸门超时不降级。
- **流式边界**：首块前可重试、可降级；首块后错误直接传播，避免重放重复文本；非流式备用候选退化为单块输出；`GenerationBaseAgent` 收到重试回调时清空累积文本并推送「生成中断，正在重试…」。
- **并发闸门**：默认 2 个许可、等待 30s；重试退避期间不占许可。

### 可观测（Langfuse）

链路：Spring AI Observation → Micrometer → OpenTelemetry → OTLP HTTP → Langfuse（只用 HTTP/protobuf）。

| 变量 | 默认 | 说明 |
|---|---|---|
| `LANGFUSE_HOST` | `https://cloud.langfuse.com` | Cloud 或自建实例地址 |
| `LANGFUSE_PUBLIC_KEY` | 空 | Langfuse public key |
| `LANGFUSE_KEY` | 空 | Langfuse secret key（Basic Auth 的另一半） |
| `LANGFUSE_SAMPLING` | `1.0` | 采样率，生产建议 0.1~0.2 |
| `LANGFUSE_CAPTURE_CONTENT` | `true` | 是否上报 prompt/completion 正文；敏感场景设 `false` 只留元数据与 token |

缺任一 key 时 exporter 不创建、启动只 WARN 一次。任务 trace 名为 `research-task`，带 `sessionId`/`userId`；每次候选尝试一条 generation（`gen_ai.prompt/completion`、token usage），重试/降级/熔断元数据写入 `llm.gateway.*` 属性。

本地指标（低基数，不含 taskId/userId/prompt）：`llm.gateway.calls`、`llm.gateway.retries`、`llm.gateway.fallbacks`、`llm.gateway.tokens`（role/candidate/type，type=input/output）、`llm.gateway.circuit.state`（0=CLOSED、1=HALF_OPEN、2=OPEN）。任务结束日志同时输出调用次数与 input/output token 总量。
健康检查 `GET /actuator/health`：全部候选 CLOSED → `UP`；存在 OPEN 但角色仍有可用候选 → `DEGRADED`；某角色全部 OPEN → `DOWN`。

## 已知约束

- **ES 索引名 `knowledge`**（`xtfcg.rag.index-name`）：查询与写入共用，勿单独修改一侧；索引不存在时写入侧自动创建。
- **ES 健康检查可能 503**：客户端 8.18.8 与服务端 8.13.4 字段不兼容（`HealthResponse.unassignedPrimaryShards`），检索正常，以 benchmark 结果为准。
- **min-score 与 embedding 模型强绑定**：`vector-min-score=0.35` 只对当前 `qwen3.7-text-embedding-flash` 标定；换模型需先用 `benchmark/p1_4/analyze_min_score.py` 重标定。
- **标签与生产域必须匹配**：`knowledge-base/metadata.yaml` 的 domain 与 `retrieval.domain` 不一致时生产检索查不到；缺失/非法 metadata 回退 `general/other`。
- **导入任务注册表为内存态**：任务状态接口在进程重启后仅能查到 pgvector 持久记录（PENDING/FAILED 残留会在下次启动自动重导）。
- **Redis 依赖**：短期记忆（键 `MEM:SESSION:{conversationId}`，用户轮次粒度，存用户输入+最终结果）与工作记忆分区（`MEM:WORKING:*`）需要 Redis 在线；未启动时记忆退化为空，任务继续。记忆仅在入口 Agent（Planner）读写，子 Agent 不落记忆，避免子任务污染对话历史。压缩触发的摘要走 plan-model（一次额外 LLM 调用，仅超预算时发生）。
- **截断与完整性**：生成类 Agent 检查 `finish_reason=length`；Writer/Reviewer 截断直接失败，Analyst 保留部分结果并标注未完成。`xtfcg.ai.report.*` 控制确定性完整性检查（`enabled`、`min-chars`、`required-sections`）：Reviewer 前置检查失败时直接返回 `quality_check.passed=false` 且不调用 LLM；Planner `done` 收尾再校验报告文件，不完整拒绝一次，仍坚持则按 `FAILED` 收尾。
- **完整性检查的章节别名**：`xtfcg.ai.report.required-sections` 的 `核心结论` 允许用标题 `结论` 替代（别名只匹配标题，不匹配正文）；其余章节仍按可见文本匹配。
- **报告章节契约兜底**：Writer 大纲在逐章生成前按 `xtfcg.ai.report.required-sections` 补齐缺失章节（例如返修建议要求改结构时），避免整篇报告生成后才被判缺章；Planner/Reviewer 提示词同时要求不得删除或重命名必需章节。
- **证据分级**：报告中的「强/中/弱」证据表按信源独立性判断——至少两个相互独立、非转载来源才算「强」；单一来源（含同源转载）标「中/弱」并注明未经交叉核验。Writer/Reviewer/Planner 提示词均已约束。
- **Writer 落盘前契约门禁**：报告保存前确定性校验必需章节、证据强度表（要求分级时必须有独立列；「强」行不得为单一/同源来源或“否/部分/间接”交叉验证）、返修「不得回退」项、正文「强信源支持」与证据表定级一致性、来源链接；失败不落盘、任务按失败收尾，结果文本列出违规项。弱模型 Writer 违反「强」规则的行会先被确定性降为「中」并同步正文表述（保守降级），结构性问题（缺列/缺链接/缺章节）仍拦截。
- **报告契约单一来源**：`xtfcg.ai.report.*` 由 `ReportContract` 渲染，注入 Planner / Writer 大纲 / Writer 章节 / Reviewer 提示词的 `{{REPORT_CONTRACT}}` / `{{REPORT_SECTION_CONTRACT}}` 占位符；提示词文件不再重复维护章节与证据规则。缺少占位符的提示词原样返回；占位符存在但契约未注入时直接报错，避免未渲染规则流向模型。
- **ReAct 历史预算**：`xtfcg.ai.react.history-token-budget`（默认 12000）与 `keep-recent-steps`（默认 2）。超预算时先压缩最旧的行动结果观察（保留 action 参数），仍超预算再压缩旧 assistant 消息的 `current_state.thinking/memory`（保留 80/120 字并加 `…[历史已压缩]` 标记，保留 action 与最近 N 步原文）；压缩后仍超预算只告警。
- **工具结果上限**：`xtfcg.ai.tools.search.max-results`（默认 5）、`content-bytes`（默认 500，UTF-8 字节）；`xtfcg.ai.tools.rag.max-top-k`（默认 5）。
- **业务缓存默认关闭**：`xtfcg.cache.enabled=false`；开启后 RAG 结果 / Embedding / Tavily 结果写入 Redis db=2（`CACHE:` 前缀，与 `MEM:*` 隔离），所有键带 TTL；Redis 故障 fail-open；`/knowledge/benchmark` 旁路缓存；知识库变更通过 `CACHE:KB:VERSION` 失效 RAG 结果。注意：内置文档启动时标签回填也会递增 `CACHE:KB:VERSION`，因此开启缓存后应用重启会使 RAG 结果缓存换版本重新计算。
- **分章节写作（灰度）**：`xtfcg.ai.writer.sectioned-enabled` 默认 `false`；开启后先大纲、再逐章生成，最后拼进 `ReportShell` 模板。任一章截断/为空/含完整 HTML 外壳、或大纲解析失败，整份报告失败且不落盘；`max-sections` 默认 8。分章节会增加大纲 + N 次章节调用。
- **Reviewer 输入**：`HtmlReportTextExtractor` 移除 `<style>/<script>` 与注释，保留 Markdown 标题、列表与表格结构；审核输入不再包含 CSS 噪声。
- **非流式 180s 硬切**：供应商对非流式请求约 180s 强制断开（应用层 `timeoutMs` 只约束流式块间空闲）。Reviewer 结构化判定走静默流式聚合（不向客户端推 chunk），kimi 长推理不再被切断；机器评估仍为非流式，实测 45s 内完成。
- **resultStep 语义**：`ReActBaseAgent.consumedSteps()` 返回实际循环步数（`currentStep-1`，至少 1）；Planner 用它估算后续子任务 `maxStep`。
- **长期记忆 schema 由 Flyway 管理**：`memory_record` / `user_preference` 由 `db/migration/V1__memory_schema.sql` 创建，`flyway_schema_history` 记录版本；已有库从 0 基线接入，重复启动为 no-op。迁移失败只告警、应用继续启动；表不存在时 Store 健康检查失败，长期记忆"不写不读"，短期/工作记忆不受影响。V1 的 `embedding` 固定 1024 维，变更维度必须新增迁移；RAG 三张表仍由 `PgVectorRepository` 运行时维护。
- **pgvector 版本**：召回在 pgvector ≥ 0.8 时启用 `hnsw.iterative_scan = strict_order`；低版本自动跳过该优化，召回仍可用。情景记忆与审计按 `long-term.episodic-retention-days` / `audit-retention-days` 清理，清理动作写 `PURGE` 审计。旧 `research_memory` 只读迁移一个版本，新写入只走 `memory_record`。
- **过期语义仅作用于召回**：`recall` 过滤 `expires_at`，管理查询 `query` 仍按 `ACTIVE` 返回；当前服务没有写入 `expiresAt` 的业务入口，该列供手工/未来场景使用。
- **conversationId 由客户端提供**：入站消息体可带 `conversationId`（如 `{"type":"client","text":"研究任务","conversationId":"tab-abc123"}`，允许字母/数字/下划线/连字符、长度 ≤128），它决定记忆键——**同一个 ID 跨多次连接复用同一份记忆**（刷新页面不丢对话），不传或非法时回退到本次 WebSocket 连接 ID（即改动前的行为，老客户端不受影响）。建议一个标签页一个 ID 并存 sessionStorage：两个标签页共用一个 ID 会并发写同一个记忆键、互相覆盖。
- **userId 可选**：入站消息可带 `{"userId":"user-1"}`（字母/数字/下划线/连字符、≤128）；非法或未传按无 userId 处理。GLOBAL 偏好的读取与写入归属都优先 `userId`，否则 `default-owner`，未配置回退 `conversationId`。
- **端口占用**：5432 为本机原生 PG17，pgvector 容器固定映射 5433。
- **网关为单实例策略**：熔断、并发闸门、重试预算均在单 JVM 内生效，多实例部署时各实例独立统计；重启后熔断状态清零。
- **备用模型只保证传输层可用**：备用候选是否支持同样的 `tool_choice` / JSON Schema / 流式协议需用真实提示词 canary（当前百炼备用候选已验证函数调用与强制 `tool_choice`）；关键角色默认 `FAIL`，不强行用备用模型产出。
- **Langfuse 内容隐私**：`LANGFUSE_CAPTURE_CONTENT=true` 会把 prompt/completion 发往 Langfuse；敏感场景关闭内容采集或只采样元数据，并确认数据出境策略。
