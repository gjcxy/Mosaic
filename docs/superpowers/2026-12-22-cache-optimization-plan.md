# 缓存与 Token 成本优化计划（2026-12-22）

> 状态：计划稿（未实施）
> 目标：降低真实研究任务的模型与外部工具调用成本，建立可度量、可回滚的业务缓存与 prompt 前缀缓存优化方案。
> 范围：RAG/Embedding/Tavily 业务缓存、ReAct 前缀缓存布局优化、输出与历史 token 瘦身。
> 非目标：不做 Writer/Analyst/Reviewer 生成结果缓存；不引入新中间件；不改多智能体架构；不改检索评测题库。

相关代码入口：
- `agent/ReActBaseAgent.java`（ReAct 循环、记忆注入、历史预算、LLM 调用）
- `agent/node/PlannerNode.java`、`agent/node/ResearcherNode.java`（记忆栅栏、预检索）
- `rag/retrieval/HybridRetriever.java`、`HybridRagSearchService.java`、`EsRagSearchService.java`
- `rag/embedding/EmbeddingService.java`、`memory/longterm/DefaultMemoryEmbeddingPort.java`
- `rag/ingest/KnowledgeImportService.java`（导入成功与 ES 同步）
- `tool/SearchTool.java`、`tool/SearchQueryRules.java`、`tool/SearchCoverageGuard.java`
- `controller/KnowledgeController.java`（`/knowledge/search`、`/knowledge/benchmark`）
- `llm/gateway/LlmMetrics.java`、`LlmTokenCounter.java`（token 指标基础）

---

## 1. 背景与现状

### 1.1 现象

真实任务运行时，第三方模型平台统计显示：
- 输入 token 缓存命中很少，绝大多数为未命中；
- 单次任务输出 token 量大（ReAct 每步 JSON、Writer 报告正文、Reviewer 结构化 JSON、Analyst 分析）；
- 预算消耗快，模型费用是主要成本项。

### 1.2 代码现状：没有业务缓存

对整个 `src/main/java` 排查后确认：
- 没有 `@Cacheable`、Caffeine、`CacheManager` 或业务级 Redis 缓存；
- 唯一带 "cache" 字样的是 `Executors.newCachedThreadPool()`；
- Redis（`127.0.0.1:6379`，`database: 2`，通过 `StringRedisTemplate`）目前只用于短期记忆（`MEM:SESSION:*`）与工作记忆分区（`MEM:WORKING:*`）。

各调用点现状：

| 调用点 | 现状 | 问题 |
|---|---|---|
| `HybridRetriever.retrieve` | 每次检索都 `EmbeddingService.embed` + pgvector + ES + RRF | 相同 query 重复调用无复用；每次都要嵌入请求 |
| `ResearcherNode.prebuildKnowledgeContext` | 每个 Researcher 启动都 `ragSearchService.search(task, 3)` | 多 Researcher/重复任务重复检索 |
| `SearchTool.searchWeb` | 每个 effective query 调一次 Tavily | 无共享缓存；`SearchCoverageGuard` 只存在于单个 Researcher 实例内 |
| `EmbeddingService.embed` | 导入分块、检索 query、长期记忆召回均直接调用 API | 相同文本反复嵌入 |
| `KnowledgeImportService` | 文件级 SHA-256 去重 + 语义去重 | 文档部分修改/重导时未命中文件指纹，仍要全量重嵌入已存在块 |
| `QueryRewriteService` | 开关默认关闭（`rewrite.enabled=false`） | 暂不构成成本项，但启用后也应纳入缓存 |

### 1.3 为什么第三方平台缓存命中少

平台展示的「缓存命中」通常是**输入侧 prompt prefix cache**（相同前缀自动复用），要区分于业务缓存。当前命中低的原因：

1. **动态记忆插在历史中间**
   `ReActBaseAgent.injectMemoryContext()` 每次把记忆区 SystemMessage 插在 `MEMORY_FENCE_START` 之后、历史之前；而 Planner 的工作记忆每轮随子任务执行/计划更新而变化。从记忆块开始的前缀每轮都不同，平台最多只能命中 `system prompt + task + fence` 前的很小一段。
2. **历史压缩会改动中段**
   `ensureHistoryBudget()` 超预算时原地压缩最旧的观察（`compactObservation`），触发时已有前缀缓存失效。
3. **能复用前缀的主要是 Planner/Researcher 的多轮 ReAct**
   Analyst/Writer/Reviewer 基本是单次调用，且 user prompt 包含任务/报告正文；不同角色模型、主备候选相互独立缓存。
4. **输出无法靠缓存解决，且会在后续轮次复利计入输入**
   每轮 `AgentOutput` 的 `current_state.thinking/memory` 会作为 assistant 消息保存在历史中，下一轮整段重发；输出写得多，后续输入就涨得多。Writer 的整篇 HTML 与 Reviewer 的长 JSON 是输出大头。
5. **前提待确认**
   需确认当前供应商/模型是否确实支持自动前缀缓存及最小缓存前缀长度；若不支持，布局优化命中不会变化，应把重点放在业务缓存与输出瘦身。

### 1.4 关键判断

- 业务缓存（Redis 存 RAG/搜索/嵌入结果）只能省**重复的工具/检索/嵌入调用**，不能减少 Writer/Analyst/Reviewer 的一次性生成输出；单次新主题任务收益有限，重复主题/多轮/重试场景收益大。
- 单次任务预算的大头在 **LLM 输出 + 随轮次增长的输入**；最值得做的是：
  1. 业务缓存（低风险，补重复调用）；
  2. Prompt 前缀布局优化（提升平台输入缓存命中）；
  3. 输出与历史 token 瘦身（直接减少输入/输出）。

---

## 2. 缓存目标与指标

### 2.1 目标

1. **降成本**：降低重复 RAG/Tavily/Embedding 调用次数，提升输入 token 前缀缓存命中，降低单任务总 token 与费用。
2. **不降质量**：检索指标、契约门禁/canary、真实任务审核通过率不退化。
3. **高可用**：缓存只是加速层，Redis 不可用时 fail-open，任务照常完成。
4. **可观测**：缓存命中/未命中/错误/延迟、各角色 token 消耗可统计。

### 2.2 先建基线（Phase 0，任何优化前必须完成）

对 1~2 次真实任务（记录 `conversationId`）统计：

| 指标 | 采集方式 |
|---|---|
| 平台输入缓存命中 token / 未命中 token | 模型平台账单/控制台或响应 usage 明细（若提供）；按角色拆分 |
| 各角色 input/output token | 现有 `llm.gateway.tokens` 指标 + 任务收尾日志；可补按 Agent 汇总日志 |
| 总 LLM 调用次数、重试/降级次数 | 网关指标 `llm.gateway.calls/retries/fallbacks` |
| RAG 检索次数、Tavily 搜索次数、Embedding 次数 | 新增调用计数或先用日志统计 |
| 单任务总耗时、各阶段耗时 | 现有日志/Langfuse trace |
| 检索命中率/质量基线 | 现有 120 题 benchmark（缓存需旁路）与契约 canary |

### 2.3 指标定义

- **业务缓存命中率**（按域）：`hits / (hits + misses)`，分 `rag` / `search` / `embedding`。
- **缓存读延迟**：命中路径 p50/p95；**未命中额外开销**：一次 Redis 读/写的 p50/p95。
- **prompt 前缀缓存率**：`平台 cached input tokens / 总 input tokens`（Planner、Researcher 分开看）。
- **输出 token**：每任务 completion tokens 总量，及 Planner/Researcher/Analyst/Writer/Reviewer 分角色值。
- **历史 token**：Planner/Researcher 每步 ReAct 请求的 input tokens 估计/实际值。
- **端到端单任务模型费用**：按供应商计费口径（缓存命中输入单价、未命中输入单价、输出单价）估算。
- **安全指标**：缓存错误率、Redis 降级次数、非法/损坏缓存值次数。

### 2.4 验收目标（基线实测后锁定阈值）

| 项 | 建议目标 |
|---|---|
| 重复查询 RAG 缓存命中率 | 相同归一化 query 重复执行时 ≥ 80% |
| 重复查询 Tavily 缓存命中率 | 相同 effectiveQueries 重复执行时 ≥ 80%（错误/空结果不缓存） |
| Embedding 相同文本缓存命中率 | 导入重复块/重复 query ≥ 90% |
| 缓存命中读取延迟 | p95 < 20ms；未命中额外开销 p95 < 10ms |
| Prompt 前缀缓存 | 长 ReAct 任务（Planner ≥10 步）平台 cached input 占比 ≥ 30%，或较基线提升 ≥ 20pp（以 Phase 0 为准） |
| 输出/历史瘦身 | 单任务输出 token 下降 ≥ 20%，ReAct 每步 input token 下降 ≥ 15%，质量门禁/canary 通过 |
| 端到端成本 | 重复执行同一任务时总模型费用较基线下降 ≥ 20~30%（阈值按基线校准） |
| 可用性 | Redis 故障注入下任务成功率 100%，仅告警并走原计算链路 |

---

## 3. 缓存分层设计

### 3.1 分层总览

```
L0 模型平台前缀缓存（输入 token，只读，通过 prompt 布局优化）
└─ System prompt + task + 已有历史（稳定前缀） → 动态记忆/当前状态放到尾部

L1 业务结果缓存（Redis，本计划实现）
├─ L1-a RAG 检索结果缓存（HybridRagSearchService 生产路径）
├─ L1-b Query Embedding 内容缓存（EmbeddingService，可按入口旁路）
├─ L1-c Tavily 搜索结果缓存（SearchTool）
├─ L1-d 导入分块 Embedding 缓存（KnowledgeImportService/EmbeddingService）
└─ L1-e Query 改写缓存（rewrite.enabled 开启后再接，当前默认关闭）

L2 任务/子任务结果缓存 —— 不做（上下文强依赖，key 命中率低且易复用错误上下文）
L3 LLM 生成结果缓存 —— 不做（Writer/Analyst/Reviewer 每次 prompt 不同；只考虑未来对纯确定性辅助调用）

并行工作流（非缓存，但直接降成本）：
  Prompt 前缀布局优化 + 输出/历史 token 瘦身
```

### 3.2 L0：Prompt 前缀缓存布局

改动 `ReActBaseAgent` 消息装配顺序：

- 当前顺序：`System` → `User(task)` → `MEMORY_FENCE_START` → **记忆区 SystemMessage（每轮重插）** → ReAct 历史 → `当前状态`。
- 目标顺序：`System` → `User(task)` → `MEMORY_FENCE_START` → ReAct 历史 → **记忆区 SystemMessage** → `当前状态`；即把动态记忆块从历史前移到历史后、状态前。
- 附加要求：
  - 记忆内容与上一轮完全相同时，不重建/不替换消息，保持字节一致；
  - `buildCurrentParse` 与 `injectMemoryContext` 的顺序需调整为先刷新记忆再追加状态（或按位置插入），保证状态始终在末尾；
  - `MEMORY_FENCE_START` 与 `PlanningStatusContext`/`BrowserStatusContext` 语义保持成对（「任务历史记忆到此结束」在状态前）；
  - `ensureHistoryBudget` 压缩只在超预算时触发，并尽量不修改更早的前缀；
  - 检查 Writer 分章模板：稳定部分（system + task + title + outline）在前、变化部分（heading + focus）在后，确保多章调用可共享前缀；
  - 若模型供应商需要显式缓存控制参数，另行评估（不在本轮默认实现）。
- 风险：所有 Agent 的提示词顺序改变，需用契约 canary + 真实任务验证；该改动单独提交，便于回滚。

### 3.3 L1-a：RAG 检索结果缓存

- 接入点：`HybridRagSearchService.search(query, topK, filter)`（生产检索入口：`RagTool`、`ResearcherNode.prebuildKnowledgeContext`、`/knowledge/search`）。
- **不在** `HybridRetriever.retrieve` 内部加缓存；`/knowledge/benchmark` 直接调用 `HybridRetriever`，保持评测结果与延迟可复现，避免缓存污染评测。
- 缓存内容：格式化后的命中文本列表（`[文档] ... [章节] ... 内容`）或 `RetrievalHit` 列表（二选一，建议存格式化前 `RetrievalHit`，便于将来策略变化；但 `HybridRagSearchService` 对外返回字符串，可缓存字符串，序列化更小）。
- 不缓存条件：
  - embedding 调用失败、pgvector 不可用、ES 查询异常（降级结果）；
  - 空结果（避免瞬时故障被固化，且空结果重复查询价值低）。
- 命中路径：Redis 读 → 反序列化 → 校验 schema；异常/损坏按 miss 处理并删除该 key。

### 3.4 L1-b：Embedding 内容缓存

- 接入点：`EmbeddingService.embed(List<String>)` 外层或内部增加内容哈希缓存（按单条文本拆分命中，未命中的才组批量请求）。
- Key 材料：归一化文本 SHA-256 + `modelName` + `dimensions` + schema 版本。
- 缓存内容：`float[]`，序列化建议 Base64 编码 float32（1024 维约 4KB）或 JSON 数组（约 20KB）；限制单值大小。
- 旁路：`/knowledge/benchmark` 延迟测试与 benchmark 复跑时建议关闭或清空缓存，避免掩盖真实嵌入耗时（增加配置开关或仅对生产查询/导入开启）。
- 覆盖：导入分块（`KnowledgeImportService`）、检索 query（`HybridRetriever`）、长期记忆召回（`DefaultMemoryEmbeddingPort`）。

### 3.5 L1-c：Tavily 搜索结果缓存

- 接入点：`SearchTool.searchWeb(String query)`，在 `SearchQueryRules.effectiveQueries(query)` 之后对有效 query 列表做 key（相同有效查询即使原始写法不同也可命中）。
- 缓存内容：成功且非空的格式化搜索结果文本；**不缓存**失败/无响应/无结果提示。
- TTL：建议 1~6 小时（新闻/实时数据需新鲜度；配置可调）。
- 注意：`SearchCoverageGuard` 仍是每个 Researcher 实例独立的防重复机制，缓存位于全局共享层，两者不冲突；缓存命中不影响覆盖度记录（守卫先执行）。

### 3.6 L1-d：导入分块 Embedding 缓存

- 复用 `EmbeddingService` 的内容哈希缓存即可：同一文本块（即使文件变化但块内容未变）直接命中，避免重导时全量重新嵌入。
- 语义去重逻辑（`repository.maxSimilarity` ≥ 0.92）与入库流程不变，缓存不改变去重结果。
- 文档内容哈希（文件级）去重已有，保持不变。

### 3.7 失败与降级策略

- 所有缓存读写 `try/catch` fail-open：Redis 异常只 WARN（限频日志），调用方走原始计算路径，绝不抛出到任务层。
- 缓存值反序列化失败/字段缺失/超长：删除 key 后按 miss 计算。
- 缓存写入失败不影响返回。
- 可选优化（Phase 1 之后）：批量/并行相同 key 的单飞（single-flight）本地互斥，避免同一时刻多个 Researcher 同时 miss 重复调用；不引入分布式锁。
- 缓存总开关 kill switch：`xtfcg.cache.enabled=false` 时所有缓存代码走直通路径。

### 3.8 配置示例

```yaml
xtfcg:
  cache:
    enabled: false                 # 总开关（灰度/回滚）
    key-prefix: CACHE
    redis-command-timeout-ms: 200  # 单次缓存操作的软超时（实现时按客户端配置评估）
    rag:
      enabled: true
      ttl-seconds: 86400           # 24h；知识库变更靠版本号失效
    embedding:
      enabled: true
      ttl-seconds: 604800          # 7d；模型/维度变化靠 key 隔离
    search:
      enabled: true
      ttl-seconds: 21600           # 6h；按业务时效性调整
    rewrite:
      enabled: false
      ttl-seconds: 86400
```

---

## 4. 缓存 Key 设计

### 4.1 命名规范

- 前缀统一大写，与现有 Redis 键风格一致（`MEM:SESSION:*` / `MEM:WORKING:*`）：
  - `CACHE:RAG:v1:<sha256>`
  - `CACHE:EMB:v1:<sha256>`
  - `CACHE:SEARCH:v1:<sha256>`
  - `CACHE:REWRITE:v1:<sha256>`（启用后）
  - 版本键：`CACHE:KB:VERSION`（整数）
- 所有 key **禁止包含原始用户 query/任务文本**，只使用规范化字段的 SHA-256 十六进制摘要（取前 32 位 hex 即可，冲突概率可忽略；也可用完整 64 位，键长可控）。
- 规范化规则：
  - 文本：Unicode NFC、首尾 trim、连续空白折叠为单空格；英文小写可选（建议统一 lowercase 拉丁字符，中文保持不变）；空串直接不缓存。
  - 字段顺序固定，拼接成 canonical string 后 hash；文本与字段之间用不可见分隔符（如 `\u001f`）并带 schema 版本，避免拼接歧义。
- 值统一 JSON（UTF-8），包含 `schema` 字段；大小上限（如 64KB），超限不缓存并告警。

### 4.2 各类 Key 字段

| 缓存 | key 组成（canonical，按顺序） | 说明 |
|---|---|---|
| RAG 结果 | `"rag"`, schema `v1`, `normalize(query)`, `topK`, `filter.domain`, `filter.docType`, `configFingerprint`, `kbVersion` | `configFingerprint` = 影响检索结果配置的短哈希：`rrfK`、`perChannelMultiplier`、`vectorMinScore`、`rerank.enabled/model/topN/maxDocChars`、`rewrite.enabled`（force=false 的生产路径）；不含 `topK` 之外的阈值变化时改配置会自动换键 |
| Embedding | `"emb"`, schema `v1`, `normalize(text)`, `modelName`, `dimensions` | 不含 API key/baseUrl；换模型/维度自然换键 |
| Tavily 搜索 | `"search"`, schema `v1`, canonical effectiveQueries（保持顺序的数组 JSON）, `maxResults`, `contentBytes` | 用 `SearchQueryRules.effectiveQueries` 处理后的列表；不直接存用户原始 query；不包含 Tavily key |
| Query 改写 | `"rewrite"`, schema `v1`, `normalize(query)`, `model`, `maxQueries` | 开关默认关闭，启用后再接入 |
| 知识库版本 | `CACHE:KB:VERSION` | `INCR` 生成；所有 RAG key 必须拼入该值 |

示例（伪代码）：

```text
raw = join("\u001f", [
  "rag", "v1", normalize(query), str(topK),
  nullToEmpty(filter.domain), nullToEmpty(filter.docType),
  configFingerprint, kbVersion
])
key = "CACHE:RAG:v1:" + sha256Hex(raw).substring(0, 32)
```

### 4.3 值结构

- RAG 值：`{"schema":1,"items":[{"title":"...","heading":"...","content":"...","score":0.0}]}` 或直接缓存格式化字符串列表 `{"schema":1,"lines":["[文档] ..."]}`（推荐后者，与 `RagSearchService.search` 返回类型完全一致）。
- Search 值：`{"schema":1,"text":"搜索结果格式化文本"}`。
- Embedding 值：`{"schema":1,"dims":1024,"encoding":"f32base64","data":"..."}`。
- 反序列化必须校验 schema、字段类型与数组上限（防脏数据/内存放大）。

### 4.4 不进入缓存的内容

- LLM 生成的报告/分析/审核结果（成本与错误风险高，命中率低）。
- 用户私有对话/记忆内容、偏好、任务分区。
- 带权限差异且未来可能按用户过滤的数据（除非权限 scope 进入 key；当前知识库按 domain/docType 全局共享，可缓存）。

---

## 5. 缓存失效与一致性

### 5.1 失效矩阵

| 缓存 | 主动失效 | 兜底 TTL | 一致性语义 |
|---|---|---|---|
| RAG 结果 | 知识库版本号 `CACHE:KB:VERSION` 递增（新 key 生效，旧 key 自然过期） | 24h | 导入完成后新 query 可见新版本；旧 key 不再被读到 |
| Embedding | 无（模型/维度/schema 在 key 中） | 7d | 相同文本同模型永久可取（TTL 清理） |
| Tavily 搜索 | 无 | 6h（可调） | 接受最终一致；时效敏感内容靠 TTL |
| Query 改写 | 无（模型/参数在 key 中） | 24h | 同上 |
| 配置变更 | 配置指纹进入 key（RAG）；其它变更随部署/开关 | 随 TTL | 改配置后自动换 key；不做批量删除 |

### 5.2 知识库版本号

- 生成：`CACHE:KB:VERSION` 不存在时以 `INCR` 初始化/递增；读取时若 Redis 不可用退回本地进程内版本（降级为不失效/TTL 保底）。
- 递增时机：
  1. `KnowledgeImportService` 导入成功（pgvector 入库+导入记录 SUCCESS 后）；
  2. ES 异步同步 `syncToEs` 完成后（成功或异常都递增一次，避免「pgvector 已更新但 ES 仍旧」的窗口被长期缓存；ES 失败本身是既有降级行为）；
  3. `backfillMetadata` 标签更新后；
  4. 失败任务重试成功（走同一成功路径）。
- 实现注意：避免多个递增导致无意义换版本，可在导入任务收尾回调只递增一次；旧 key 不主动扫描删除（禁止 `KEYS *`/生产大范围 `DEL`），依靠 TTL 与版本隔离。
- 缓存读取时若 `kbVersion` 读取失败：直接走 miss/原检索，不抛异常。

### 5.3 降级与脏数据保护

- **不缓存降级结果**：`HybridRetriever` 需要显式返回/标记通道异常（embedding 失败、pgvector 不可用、ES 抛异常）或缓存只在两通道均正常且结果非空时写入。若暂时无法区分，先只在 `HybridRagSearchService` 外层使用结果非空且调用无异常作为条件；后续再细化。
- **不缓存错误响应**：Tavily 超时/失败/无响应/「未搜索到任何结果」不写入。
- **损坏值**：反序列化异常日志 + `DEL` + 按 miss 重新计算。
- **并发击穿**：可选本地单飞（ConcurrentHashMap<key, CompletableFuture>）或容忍少量重复；不引入 Redis 分布式锁（单实例部署为主）。
- **Schema 变更**：`v1` → `v2` 自然隔离旧键；部署后旧键由 TTL 清掉。
- **测试隔离**：单元测试使用 fake cache；避免测试污染生产 Redis；必要时用独立 key-prefix。

---

## 6. 存储选型

### 6.1 选型结论：复用现有 Redis（`StringRedisTemplate`）

- 现有配置：`spring.data.redis`（`127.0.0.1:6379`，db=2，已有密码配置），Spring Data Redis 依赖已存在，无需新增依赖。
- 项目目前是单实例但已有 Redis 基础设施（记忆模块依赖）；使用 Redis 便于未来多实例共享与统一 TTL，优于仅本地 Caffeine。
- 可选：本地 Caffeine 作为 L1 热缓存（后续如 Redis 读延迟成为瓶颈再评估），本轮不引入。
- 所有缓存 key 使用独立前缀 `CACHE:`，与 `MEM:` 命名隔离；不新增 Redis DB（避免改连接配置），生产若需隔离可后续拆独立实例/DB。

### 6.2 内存与淘汰策略注意

- 缓存条目必须设置 TTL，禁止无 TTL 写入；单条值限制 ≤64KB；key 仅 32~64 位 hash。
- 与记忆数据共用 db=2 时，确认 Redis `maxmemory-policy` 不会让缓存挤掉记忆键：建议 `volatile-lru`/`allkeys-lru` 评估，或生产将缓存独立实例/DB（列为运维注意事项，不在本轮代码强依赖）。
- 禁止 `KEYS *` 清理；版本号方式失效；监控 `CACHE:*` 键数量与内存占用。

### 6.3 序列化与性能

- JSON 文本（Hutool `JSONUtil` 已在项目中）或紧凑格式；Embedding 用 Base64 float32 减少体积。
- Redis 调用超时配置化（建议 100~200ms 级，失败即快速降级）；缓存读写不阻塞任务关键路径。
- 指标：Micrometer 计数器/计时器（`cache.gets` tag: domain/result=hit|miss|error；`cache.get.latency`），低基数、不含 query 原文。

---

## 7. 安全与权限

1. **Key 不含原文/PII**
   - query 规范化后只存 SHA-256；日志只打印 domain/hit/miss/耗时/key 前缀，不打印原始 query 或缓存正文。
   - 现有日志中已有 query 打印属于既有行为；缓存路径新增日志不重复暴露内容。
2. **租户/权限隔离**
   - RAG 缓存 key 包含 `filter.domain` 与 `filter.docType`；未来若引入用户级权限过滤（ACL/visible scope），必须把权限范围加入 key，否则不得共享缓存。
   - 当前仅缓存全局共享知识库结果与公开网络搜索结果；不缓存会话/长期记忆/用户偏好等私有数据。
   - 多用户共享同一 query 的公开知识检索结果可接受；若后续多租户，需按 tenantId 前缀隔离。
3. **缓存投毒与数据完整性**
   - 只有服务端内部组件写缓存，客户端无法直接写入；值校验 schema/长度/条目数；异常值丢弃。
   - 不缓存任何由 LLM 生成、未经确定性校验的内容（避免错误扩散）。
4. **供应商前缀缓存的隐私**
   - Prompt 前缀缓存发生在模型供应商侧；遵守现有供应商数据条款；确认 `LANGFUSE_CAPTURE_CONTENT`/平台留存策略不变。
   - 不在 prompt/缓存 key 中放 API key、密码、内部路径等敏感信息。
5. **Redis 访问安全**
   - 复用现有密码/网络隔离配置；不新增暴露缓存内容的 REST 接口；若后续加缓存统计接口默认关闭/仅管理员。
   - 缓存写操作限流/错误日志限频，避免 Redis 故障时日志风暴。
6. **资源滥用**
   - 限制最大缓存值、数组长度；所有键带 TTL；监控 Redis 内存与 key 数量，设置告警阈值（运营项）。

---

## 8. 实现步骤

> 约定：按阶段提交；每阶段只跑受影响模块定向测试；不修改 benchmark 题库与已有评测结论；未完成 Phase 0 基线前不开启生产缓存。

### Phase 0：基线测量与可观测（前置）

- [ ] 确认模型平台是否支持自动 prefix caching、计费口径与最小缓存前缀；记录现有 1~2 次真实任务的平台缓存命中/未命中 token、总输出 token。
- [ ] 基于现有 `llm.gateway.tokens` 指标/日志，补一份按 Agent 角色汇总的 input/output token 记录（任务收尾日志输出即可，低改动）。
- [ ] 统计并记录 RAG 检索次数、Tavily 次数、Embedding 次数基线（日志统计或临时计数）。
- [ ] 产出基线数据表（作为第 9 节验收对比基准）。

### Phase 1：缓存基础设施

- [ ] 新增包 `com.xtfcg.orchestraresearch.cache`：
  - `CacheProperties`（`xtfcg.cache.*`：enabled、key-prefix、各域 TTL、超时、max-value-bytes）；
  - `CacheService`（基于 `StringRedisTemplate`：get/set/delete/incr，统一 try/catch fail-open、TTL、值大小校验、损坏值处理）；
  - `CacheKeys`（文本规范化 + canonical 拼接 + SHA-256；提供 `ragKey` / `embeddingKey` / `searchKey` / `kbVersionKey`）；
  - `CacheMetrics`（Micrometer 命中/未命中/错误/延迟，tag 低基数）。
- [ ] `application.yaml` 增加 `xtfcg.cache.*` 配置块，默认 `enabled: false`。
- [ ] 单元测试：key 规范化与稳定性、TTL 参数、Redis 异常 fail-open、损坏值按 miss、超长值拒绝。

### Phase 2：RAG 与 Embedding 缓存

- [ ] `EmbeddingService` 增加内容哈希缓存（或包装 `CachedEmbeddingService`）：
  - 按单条文本查缓存 → 未命中组批调用 → 写回；失败不写缓存；
  - 批量接口保持返回顺序与维度校验；预留 benchmark 旁路（缓存命中不参与延迟测量）。
- [ ] `HybridRagSearchService.search(query, topK, filter)` 增加 RAG 结果缓存：
  - 先读版本号；拼 key；命中直接反序列化返回；
  - 未命中调用 `HybridRetriever`；仅在无异常、结果非空时写缓存；
  - 失败/降级不写缓存；`/knowledge/benchmark` 路径不经过本缓存。
- [ ] `KnowledgeImportService`：导入成功与 ES 同步完成时递增 `CACHE:KB:VERSION`；`backfillMetadata` 后递增；版本号读取失败降级。
- [ ] 单元测试：缓存命中不调用 retriever；降级/空结果不写；版本变化换 key；损坏值重算；concurrency 基本场景。

### Phase 3：Tavily 搜索缓存

- [ ] `SearchTool.searchWeb`：先 `effectiveQueries`，查缓存；未命中执行现有逐条 Tavily + 轮转合并；成功非空才写缓存；保留失败/无结果提示逻辑不变。
- [ ] 单元测试：相同 effectiveQueries 命中、不同 query 不命中、异常不写缓存、TTL 配置、缓存关闭直通。

### Phase 4：Prompt 前缀布局优化（独立提交）

- [ ] 调整 `ReActBaseAgent`：
  - `injectMemoryContext` 将记忆区 SystemMessage 放在 ReAct 历史之后、当前状态之前；
  - 调整 `buildCurrentParse`/`injectMemoryContext` 调用顺序或插入位置，保证状态消息始终在列表尾部；
  - 记忆文本未变化时跳过替换；保留 `MEMORY_FENCE_START` 与状态模板成对语义；
  - `ensureHistoryBudget` 保持原有压缩行为，避免无必要的早期改动；
  - 检查 `WriterNode` 分章 user 模板字段顺序（task/title/outline 在 heading/focus 前）。
- [ ] 单元测试：消息顺序断言、记忆刷新后位置正确、历史预算压缩、取消/状态不变；既有 ReAct/Planner/Researcher 回归定向测试通过。
- [ ] 实测对比：同一长任务前后平台 cached input token 比例；契约 canary 通过后才保留改动；记录基线对照。

### Phase 5：输出/历史 Token 瘦身

- [ ] 收紧提示词：
  - `ResearchPlannerSystem` / `BrowserCollectorSystem`：`current_state.thinking`、`memory` 要求简短（如 ≤100~200 字、不复述工具结果、只记关键决策/计数/缺口）；
  - `done.text` 以结论要点/文件引用为主，不粘大段原文；
  - `QualityReviewerPrompt` / 机器评估/结构化 JSON 的 `memory`/`thinking` 要求简洁，必填结构化字段不变；
  - 检查 `maxTokens` 仅作为上限而非目标长度。
- [ ] 可选：`ensureHistoryBudget` 除压缩旧观察外，对旧 assistant 消息里的 `current_state` 做摘要/截断（先评估质量影响，默认保守）。
- [ ] 指标验证：任务结束日志输出分角色 output token；记录改前后差异；契约 canary/真实任务质量对比。
- [ ] 不改 `xtfcg.ai.react.history-token-budget` 默认值，除非数据证明可安全降低。

### Phase 6：灰度与文档

- [ ] 本地/测试启用 `xtfcg.cache.enabled=true`，连续跑两次同一任务/查询，核对命中、延迟、日志与 Redis 键 TTL。
- [ ] 真实任务对比基线（需 API 额度就绪后执行）；更新 README 中缓存/成本相关说明（不提前改 52→120 评测结果，等 benchmark 复跑）。
- [ ] 保留 kill switch：`xtfcg.cache.enabled=false` 一键回退。

---

## 9. 验收标准

### 9.1 功能与可靠性

- [ ] 缓存关闭时行为与当前完全一致（零额外调用）。
- [ ] 相同规范化输入两次请求：第二次命中缓存，不重复调用对应外部服务（RAG/Tavily/Embedding）。
- [ ] Redis 不可用/超时/写失败：任务正常完成，日志有 WARN（限频），无异常抛出。
- [ ] 降级/失败/空结果不写入缓存；损坏缓存值不影响任务且会被清理。
- [ ] 每次缓存写入都有 TTL；无 `KEYS *` 清理；无原始 query 出现在 key/新增日志中。
- [ ] 知识库新增/重导/标签回填后，版本号递增，新 query 不再命中旧结果，新内容可被检索到。
- [ ] `/knowledge/benchmark` 结果与延迟不受缓存影响（旁路验证）。
- [ ] 缓存统计指标可读（hit/miss/error/latency，分域）。

### 9.2 性能与成本（以 Phase 0 基线校准）

| 项 | 验收要求 |
|---|---|
| RAG 重复查询命中率 | 相同归一化 query 重复执行 ≥ 80% |
| Tavily 重复查询命中率 | 相同 effectiveQueries 重复执行 ≥ 80% |
| Embedding 命中率 | 相同文本重复嵌入 ≥ 90% |
| 缓存命中延迟 | RAG 缓存命中 p95 < 20ms；未命中额外开销 p95 < 10ms |
| 平台前缀缓存 | 长 ReAct 任务（≥10 步）cached input 占比 ≥ 30% 或较基线 +20pp |
| 输出/历史 token | 单任务 output token 较基线下降 ≥ 20%；ReAct 每步 input token 下降 ≥ 15% |
| 端到端成本 | 重复执行同一任务/主题，模型总费用较基线下降 ≥ 20~30% |
| Redis 资源 | 缓存键均有 TTL；单值 ≤ 64KB；内存增长在约定预算内 |

### 9.3 质量回归

- [ ] 受影响模块定向单测全绿（cache、Embedding、RAG 检索、SearchTool、ReAct 消息装配等）。
- [ ] 契约 canary（dry-run / 单测）通过；现有 Writer 契约门禁/审核测试不回归。
- [ ] 120 题检索 benchmark 在旁路缓存下指标与改动前一致；不因缓存改变评测结论。
- [ ] 真实任务：契约门禁/审核通过情况与基线持平或更好；无因 prompt 布局/提示词瘦身导致的异常失败。

### 9.4 回滚与交付物

- [ ] kill switch `xtfcg.cache.enabled=false` 可立即回退业务缓存，无需改代码/清数据。
- [ ] Phase 4（prompt 布局）与 Phase 5（提示词瘦身）独立提交，可按 commit 回滚。
- [ ] 交付：实现代码 + 配置 + 单测 + 指标日志；README/运维说明补充缓存开关、TTL、失效方式与基线数据。
- [ ] 未达标项记录原因与后续调整（阈值、TTL、缓存范围），不以牺牲质量换成本。

---

## 附：优先级与工作量建议

| 顺序 | 工作项 | 收益 | 风险/成本 | 依赖 |
|---|---|---|---|---|
| 1 | Phase 0 基线测量 | 必要前提 | 低（需一次真实任务额度） | API Key/额度 |
| 2 | Phase 1 + 2 RAG/Embedding 缓存 | 中（重复查询/重导明显） | 低；改动局部 | Redis 可用 |
| 3 | Phase 3 Tavily 缓存 | 中（省外部配额/费用） | 低 | 同上 |
| 4 | Phase 4 Prompt 前缀布局 | **高**（输入 token 大头） | 中：改所有 ReAct Agent 消息顺序，需 canary/真实验证 | 平台缓存支持确认 |
| 5 | Phase 5 输出瘦身 | **高**（直接减输出+历史复利） | 中：提示词改动需质量验证 | canary/真实任务 |
| 6 | Phase 6 灰度与文档 | — | 低 | 上述完成 |
