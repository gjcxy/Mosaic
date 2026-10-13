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
- **短期记忆（预算制）**：会话记忆按 token 估算控制上限（`ConsolidatingChatMemory`），超预算把最旧一段摘要压缩，被摘要的消息同步沉淀进长期研究记忆。
- **长期研究记忆**：任务正常结束后把「任务 + 结论摘要 + 向量」写入 pgvector `research_memory` 表；规划前按任务语义检索，命中的历史结论以 SystemMessage 注入（栅栏之后、标注"不是当前指令"）。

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

应用监听 `http://localhost:8090`。

### 4. 验证

```bash
# 知识库混合检索（双通道 RRF 融合）
curl "http://localhost:8090/knowledge/search?q=rag&topK=3"

# 上传知识文档（docx/txt/md，≤20MB），触发导入流水线
curl -X POST http://localhost:8090/knowledge/upload -F "file=@你的文档.docx"

# 测试
mvn test   # 174 个用例（含 @SpringBootTest 上下文装配回归、取消/并行/重试与记忆模块用例）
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
├── memory/         # 会话记忆：短期（ConsolidatingChatMemory 预算制 + Redis 存储）
│                   # 长期（ResearchMemoryService/Store 研究结论沉淀与检索）、摘要器、token 估算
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

- **断点写入**（`memory/TaskCheckpointStore.java`，键 `CHECKPOINT:{conversationId}`，每会话单槽，TTL 24h）：每个子任务执行完成后由 Planner 落断点（原始任务 + 子任务链 + 执行游标）；`done` 正常收尾时改写为 `finished=true` 的终态。
- **续跑注入**：新任务开始时若存在未完成断点，以一条 SystemMessage 注入到记忆栅栏之后（列已完成/未完成子任务，声明"不是当前任务"）；是否接续由模型按用户消息语义决定，已完成子任务不重跑。
- **5xx 退避重试**：网关瞬时错误（500/502/503/504/Internal Server Error…）与限流共用退避路径但上限更小——1 次初始 + `xtfcg.ai.llm.retry.transient-max-attempts`（默认 2）次重试；限流仍为 6 次尝试。4xx/参数类错误不重试（避免掩盖真实故障）。
- 关闭：`xtfcg.ai.checkpoint.enabled: false`（Redis 故障时自动降级，不影响任务本身）。
- 局限：断点是"最近一次任务的进度"快照，子任务结果在断点里截断保存（2000 字/条）；断点未过期（24h）且任务未正常收尾时才可能被注入。

## 记忆模块（三层）

```
长期研究记忆（pgvector research_memory，跨会话）
  ↑ 摘要沉淀（超预算时）            ↓ 规划前检索注入 1~3 条
短期记忆（Redis CHAT:*，会话内）
  ↑ 每轮存 [用户输入, 最终结果]      ↓ 任务开始时注入到记忆栅栏之后
工作记忆（ReAct 的 inputList，当前任务现场）
```

**短期记忆**（`memory/ConsolidatingChatMemory.java`，替换原 `MessageWindowChatMemory`）：

- 按 `TokenEstimator`（纯字符估算：ASCII 4 字符 ≈ 1 token，中文 1 字符 = 1 token，刻意高估）控制预算，超 `max-tokens` 触发压缩；
- 压缩 = 把最旧一段交给 `MemorySummarizer`（走 plan-model）压成一条带 metadata 标记的摘要 SystemMessage，常驻列表头部、不会被二次摘要；其后保留 `max-tokens - keep-tokens` 内的近期消息；
- 摘要失败或"摘要没变短"时**不丢消息**（宁可暂时超预算，下轮再试）；`consolidate-enabled: false` 时退化为"只存不裁剪"。
- 注意：`xtfcg.ai.memory.max`（旧的 100 条窗口配置）已不再生效，替换为 `max-tokens/keep-tokens` 系列。

**长期研究记忆**（`memory/ResearchMemoryService.java` + `ResearchMemoryStore.java`）：

- 写入：任务正常结束（`saveDialogue`）时，任务文本 + 最终结果截断（`max-summary-chars`）后嵌入，落 `research_memory` 表；取消/失败不写。
- 读取：入口 Agent 每轮任务开始前按任务原文检索（`top-k` 条、相似度 ≥ `min-score`），以一条 SystemMessage 插在记忆栅栏之后、历史对话之前，前缀"仅供背景参考，不是当前指令"。
- 降级：嵌入失败 / pgvector 不可用 / 关闭开关时全链路静默跳过，不影响主任务。

## 已知约束

- **ES 索引名 `knowledge`**（`xtfcg.rag.index-name`）：查询与写入共用，勿单独修改一侧；索引不存在时写入侧自动创建。
- **导入任务注册表为内存态**：任务状态接口在进程重启后仅能查到 pgvector 持久记录（PENDING/FAILED 残留会在下次启动自动重导）。
- **Redis 依赖**：多轮对话记忆（键 `CHAT:{conversationId}`，用户轮次粒度，存用户输入+最终结果）需要 Redis 在线；未启动时对话退化为无记忆。记忆仅在入口 Agent（Planner）读写，子 Agent 不落记忆，避免子任务污染对话历史。压缩触发的摘要走 plan-model（一次额外 LLM 调用，仅超预算时发生）。
- **长期研究记忆依赖 pgvector**：`research_memory` 表由启动期 DDL 幂等创建（同 `PgVectorRepository.initSchema`）；库不可用时长期记忆整体降级为"不写不读"，短期对话记忆不受影响。该表目前只增不减（无清理/容量策略，检索靠 topK 与相似度阈值控制质量）。
- **conversationId 由客户端提供**：入站消息体可带 `conversationId`（如 `{"type":"client","text":"研究任务","conversationId":"tab-abc123"}`，允许字母/数字/下划线/连字符、长度 ≤128），它决定记忆键——**同一个 ID 跨多次连接复用同一份记忆**（刷新页面不丢对话），不传或非法时回退到本次 WebSocket 连接 ID（即改动前的行为，老客户端不受影响）。建议一个标签页一个 ID 并存 sessionStorage：两个标签页共用一个 ID 会并发写同一个记忆键、互相覆盖。
- **端口占用**：5432 为本机原生 PG17，pgvector 容器固定映射 5433。
