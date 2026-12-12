# 下次会话前置清单（P0-2 开始前）

> **状态（2026-11-20）：P0-2 已完成并提交（`dea4694`）；P0-3 亦已完成并提交（`d31b417`，报告 `docs/superpowers/P0_3_QUERY_RULES.md`）。** P0-2 结果见 `docs/superpowers/P0_2_CANDIDATE_POOL.md`：multiplier=4（fetchK=20），hybrid R@3 持平 98.1%、R@5→100%、MRR 0.840→0.845、P@3 持平；难例 R@3 基线已全部 100%，+5pp 门槛无提升空间；延迟无实质变化。**下一项：P0-3**。本文件保留作环境/基线参考。
>
> 最后更新：2026-11-19
> 当前分支：`refactor/memory-api-packages`（未 push）
> 下一项：**P0-2 扩大召回候选池**（`per-channel-multiplier` 2 → 4-6）
> 一句话入口：新会话先说「继续召回优化 P0-2」，先读本文件与进度记忆。

---

## 0. 先读这些

1. 持久记忆：`C:\Users\86188\.claude\projects\D--springcloud-demo-OrchestraResearch\memory\recall-optimization-progress.md`
   - 含本轮提交、未提交状态、已知缺陷、环境。
2. `docs/superpowers/RECALL_ISSUE.md`
   - 顶部「进度（2026-11-19）」；P0-2 的目标与验收标准在第三节。
3. `docs/superpowers/P0_1_BENCHMARK.md`
   - 52 题题库、块级 gold、指标定义与基线结果。
4. `docs/superpowers/P0_0_BASELINE.md`
   - 召回基线运行、报告完整性缺陷、非流式超时等背景。
5. 本文件。

## 1. Git 状态确认（不要先改代码）

```bash
git branch --show-current          # refactor/memory-api-packages
git log -6 --oneline               # 应看到 0f61f3b / 88493a9 / 98fc765 / 757ee03
git status --short
```

应存在的已完成提交：

| 提交 | 内容 |
|---|---|
| `757ee03` | 流式调用接入候选空闲超时，避免静默流挂死 |
| `98fc765` | P0-0 召回基线报告 |
| `88493a9` | 检索命中透出块级 `chunkKey` |
| `0f61f3b` | 52 题块级评测 + Precision/MRR |

未提交/未跟踪（**用户选择暂不提交，除非下次明确要求**）：
- `README.md`（P0-1 评测表 + 此前文档同步）
- `src/main/resources/application.yaml`（运行配置）
- `docs/superpowers/STATUS.md`
- `benchmark/p0_0/` 原始日志/采集/报告/线程栈
- `benchmark/p0_1_app.log`
- `ws_research_capture.py`
- `docs/superpowers/RECALL_ISSUE.md`、`REPAIR.md`、`docs/index.html` 等既有未跟踪文件

**规则：提交前必须经用户确认；用户自己 push。**

## 2. 启动基础设施

### 2.1 pgvector（Docker）

```bash
docker ps --format '{{.Names}}\t{{.Ports}}\t{{.Status}}'
# 期望：orchestra  Up  0.0.0.0:5433->5432/tcp
# 若未运行：
docker start orchestra
```

- 容器名是 `orchestra`（不是 compose 里的 `orchestra-pgvector`；不要贸然 `docker compose up -d`，会争抢 5433）。
- 数据库：`knowledge_db`，用户 `postgres`，密码 `password`。
- 知识块快照：12 块（5 篇内置文档 11 块 + `es_dual_write_test.md` 1 块噪声）。

### 2.2 Elasticsearch 8.13.4（本机，不是 Docker）

```bash
cd /d/elasticsearch-8.13.4
ES_JAVA_OPTS="-Xms512m -Xmx512m" ./bin/elasticsearch.bat   # 后台运行
curl -s http://127.0.0.1:9201/knowledge/_count            # 期望 {"count":12,...}
```

- `application.yaml` 里必须是 HTTP `http://127.0.0.1:9201`，不是 transport 9301。
- `/actuator/health` 的 `elasticsearch` 会显示 DOWN（客户端 8.18.8 与服务端 8.13.4 缺 `unassignedPrimaryShards`），**不影响全文/hybrid 检索**；用 `_count` 和 `/knowledge/benchmark` 验证。
- ES 堆固定 512m，避免本机内存压力；本机总内存约 15.8GB，P0-0/P0-1 运行期间可用内存约 2-5GB。

### 2.3 Redis

```bash
cd /d/Redis-x64-5.0.14.1
./redis-server.exe redis.windows.conf                      # 后台运行
"/d/Redis-x64-5.0.14.1/redis-cli.exe" -a 123456 ping      # 期望 PONG
```

- 配置：127.0.0.1:6379，密码 `123456`，database 2。

### 2.4 应用

环境变量（在启动应用的 shell 中必须有）：

```bash
ZHIPU_API_KEY=...          # 仍保留；当前 embedding 已切到 DashScope
DASH_SCOPE_API_KEY=...     # 执行/规划/embedding 的主 Key
TAVILY_API_KEY=...         # 可选，网络搜索
LANGFUSE_PUBLIC_KEY=...    # 可选
LANGFUSE_KEY=...           # 可选
# LANGFUSE_HOST 未设置时默认 https://us.cloud.langfuse.com
```

启动：

```bash
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m
# 健康检查（整体可能 DOWN，只要 db/redis/llmGateway UP 即可）
curl -s http://localhost:8090/actuator/health
```

检索冒烟：

```bash
curl -s -G "http://localhost:8090/knowledge/benchmark" \
  --data-urlencode "q=Tavily API RAG" \
  --data-urlencode "strategy=hybrid" --data-urlencode "topK=2"
# 响应必须含 chunkKey（fileHash_chunkIndex）
```

## 3. 配置核对（P0-2 前）

在 `src/main/resources/application.yaml` 中确认/记录：

| 配置 | 当前工作区值 |
|---|---|
| `xtfcg.rag.hybrid.per-channel-multiplier` | `2`（P0-2 目标 4-6） |
| `xtfcg.rag.hybrid.rrf-k` | `60` |
| `xtfcg.rag.hybrid.vector-min-score` | `0.0`（等同关闭） |
| `embedding-model` | DashScope `qwen3.7-text-embedding-flash`，1024 维 |
| `agent-model` | DashScope `qwen3.8-flash`，stream true |
| `plan-model` | `kimi-k3`（403 免费额度耗尽时会降级） |
| main fallback | 当前 `qwen3.8-max-0902`；P0-0 运行时是 `glm-5.3` |
| plan fallback | `deepseek-v4.1-flash` |
| 候选 `timeoutMs` | `180000`（P0-1 运行配置，未提交） |
| `xtfcg.ai.writer.sectioned-enabled` | `true`（P0-0 attempt 2 运行配置，未提交） |
| ES `uris` | `http://127.0.0.1:9201` |
| Redis | `127.0.0.1:6379`，password `123456`，db 2 |

> `application.yaml` 是未提交的工作区文件，用户可能已改动；以实际文件为准，不要覆盖用户改动。

## 4. 跑基线（P0-2 的对照基准）

```bash
python -I benchmark/validate_questions.py
python -m unittest discover -s benchmark -p "test_*.py"
python benchmark/run_benchmark.py
```

期望（52 题，块级 gold）：

| 策略 | Recall@3 | Precision@3 | MRR@5 |
|---|---:|---:|---:|
| hybrid | 98.1% | 39.1% | 0.840 |
| vector | 94.2% | 37.8% | 0.806 |
| es | 94.2% | 37.2% | 0.888 |

- 非全策略命中题：6（≥5）。
- 若指标明显偏离：先检查知识库是否为 12 块、`/knowledge/imports` 的 fileHash 是否与 `benchmark/kb_chunks.json` 一致、embedding Key/模型是否可用；不要直接开始 P0-2。
- `run_benchmark.py` 每次会覆盖 `benchmark_result.md/json`；需要保留基线就先复制一份。

## 5. P0-2 执行要点

1. 只改配置：`per-channel-multiplier: 2` → 4-6（topK=5 时每通道预取 20-30）。
2. 重启应用使配置生效；日志确认 fetchK。
3. 跑两次 `python benchmark/run_benchmark.py`，对比：
   - Recall@3 相对基线不下降（允许 -1pp）；
   - 至少 1 个难例题型 Recall@3 提升 ≥5pp；
   - 记录 Precision@3/MRR@5；若 Precision@3 下降 >5pp，必须与 P1-3（Rerank）同批合入，不能单独上线；
   - RagTool 最终输出仍 ≤ `max-top-k`（5），单次工具输出体积不变；
   - 检索 P95 耗时增幅 ≤30%（当前 runner 不统计延迟，需要额外计时或从应用日志估算）。
4. 候选池扩大后噪声会进入融合结果；结合 P0-1 的 negation/keyword 分层观察。
5. **不要提交**；把结果写入 P0-2 报告，提交前经用户确认。

## 6. 已知坑（会直接影响下次运行）

| 坑 | 处理 |
|---|---|
| 后台任务被内存回收 | 长任务启动后不要反复起重；ES 用 512m；应用 1GB；如被回收，按用户要求再启动 |
| Windows 控制台 GBK | Python 脚本用 UTF-8 文件写输出；应用日志按 GBK 解码；`ws_research_capture.py` 已加 UTF-8 重配置 |
| Langfuse API 可能不可达 | 上次 P0-0 分析时 `http=000`；token/延迟以应用日志与 `/actuator/metrics` 为准 |
| `kimi-k3` 403 | 规划主模型免费额度耗尽，网关降级 `deepseek-v4.1-flash`；属预期，不是代码故障 |
| 主模型流式失败率高 | P0-0 观测到多次 error/cancelled，备用非流式通道承担生成；成本偏高 |
| 非流式无统一超时 | 流式已修；非流式 fallback 仍依赖 HTTP 客户端超时（P0-0 见一次 180s） |
| 报告标题缺口 | 分章节写作已生效，但缺精确「关键发现」「不足与风险」标题；独立 backlog |
| ES health DOWN | 客户端/服务端版本字段不兼容，检索正常；不要当阻塞 |
| 嵌入额度 | 智谱旧 Key 余额不足；当前 embedding 走 DashScope，确保 `DASH_SCOPE_API_KEY` 可用 |
| 题库 gold 快照 | `benchmark/kb_chunks.json` 的 fileHash 必须与 `/knowledge/imports` 一致；文档内容变化需重导并复核 goldChunks |

## 7. 验收与提交

- Java 定向：`./mvnw -Dtest='PgVectorRepositoryTest,EsRagSearchServiceTest,HybridRetrieverTest,HybridRagSearchServiceTest,KnowledgeControllerBenchmarkTest' test`
- Python：`python -m unittest discover -s benchmark -p "test_*.py"`；`python -I benchmark/validate_questions.py`
- 两次评测指标一致（允许同分顺序/边界平局差异）。
- 写 P0-2 报告；**提交前必须经用户确认**，用户自己 push。

---

**下次入口：先读本文件与 `recall-optimization-progress.md`，启动 pgvector/ES/Redis/应用，跑一次基线；基线对齐后再改 `per-channel-multiplier` 开始 P0-2。**
