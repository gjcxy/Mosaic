# 下次会话入口（召回优化主线已收尾）

> 最后更新：2026-11-23
> 分支：`refactor/memory-api-packages`（未 push，最新提交见 `git log -1`）
> 当前状态：P0-0 → P0-3、P1-1 → P1-5 与 P2-1 已完成（P2-1 网格完成，三组均未达幅度，保持 k=60；P1-5 单测 27 个通过、真实任务 0 重复；Reviewer 旧文件 ID bug 已修复）；默认 `rrf-k=60`、`vector-min-score=0.35`、`per-channel-multiplier=4`、`retrieval.domain=ai_industry`，rerank / 改写 / 结构化分块关闭；运行库为 legacy 分块 **30 篇 / 36 块**。
> 一句话入口：新会话说「继续可选优化」，先按 0.1 读文档、按 0.2 做环境准备。

## 0. 下次会话开始前（先读 / 先做）

### 0.1 必读文档（按顺序）

1. `README.md` —— 项目全貌、模块划分、默认配置与已知约束。
2. 本文件 —— 当前状态、P1-5/P2-1 结论、环境/命令/陷阱；完整进度与可选项评估见 `docs/superpowers/RECALL_OPTIMIZATION_STATUS.md`。
3. 持久记忆 `recall-optimization-progress.md`（配合 `MEMORY.md` 索引）—— 进度、默认配置、未提交项。
4. `docs/superpowers/P1_4_KB_NOISE.md` 第 8 节 —— 文档标签与检索过滤的数据与结论。
5. 标签方案（本轮已落地，改检索前先看）：
   - `docs/superpowers/specs/2026-11-22-doc-metadata-filter-design.md`
   - `docs/superpowers/plans/2026-11-22-doc-metadata-filter.md`
6. 按任务选读：`P1_2_CHUNKING.md`、`P1_5_COVERAGE.md`、`P2_1_RRF_K.md`、`RECALL_ISSUE.md` 顶部进度块、`P0_1_BENCHMARK.md`、`P0_2_CANDIDATE_POOL.md`、`P0_3_QUERY_RULES.md`、`P1_1_QUERY_REWRITE.md`、`P1_3_RERANK.md`。
7. 写代码前再看 `HELP.md` 与相关记忆：`targeted-tests-only`、`pgvector-docker-port-conflict`、`elasticsearch-instance-swap`、`concise-comments-and-commits`。

### 0.2 环境准备与对齐

```bash
# 1) 基础设施
docker ps --format '{{.Names}}\t{{.Ports}}'          # 期望 orchestra :5433
curl -s http://127.0.0.1:9201/knowledge/_count        # 期望 36
"/d/Redis-x64-5.0.14.1/redis-cli.exe" -a 123456 ping  # PONG

# 2) 环境变量（新终端需重新设置）
#    ZHIPU_API_KEY / DASH_SCOPE_API_KEY / TAVILY_API_KEY

# 3) 启动应用（默认 legacy + min-score 0.35 + retrieval.domain=ai_industry）
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m

# 4) 等日志出现「知识库域分布」，期望：
#    ai_industry=25, ai_agent=1, ai_product=1, ai_rag=1, engineering=1, general=1

# 5) 基线对齐
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/run_benchmark.py
#    期望 hybrid R@3 94.2% / R@5 100% / P@3 35.3-35.9% / MRR 0.787 / NDCG 0.821-0.822

# 6) 生产域隔离检查
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_4/check_domain_filter.py
#    期望 越域命中: 0
```

**跑 Maven 测试前先停 :8090 对应 Java 进程**（`target` 争用会卡住）。

### 0.3 一句话状态

P1-4 已全部收尾：扩库 30 篇/36 块、min-score 0.35、multiplier 保持 4、结构化分块仍关闭、文档 domain/doc_type 标签与生产域过滤已落地。下一步是 P1-5 覆盖度跟踪。

## 1. 今天完成情况（2026-11-22 ~ 11-23）

### 1.1 P1-4 扩库与调参

- 扩库：24 篇 AI 产业研究合成 md 加入 `src/main/resources/knowledge-base/`，运行库 30 篇/36 块；原 12 块 chunkKey 不变，题库 gold 无需重映射。提交 `f9baaa3`。
- `vector-min-score`：0.75 不可行（gold 相似度最高 0.660、中位数 0.482），按分布定为 **0.35**。实测连续两次一致：R@3 94.2% / R@5 100% / P@3 36.5% / MRR 0.789 / NDCG 0.824；相对 0 阈值 +1.9pp / +3.8pp / +1.2pp / +0.027 / +0.035。
- multiplier 4 vs 6：6 无收益（R@3 -1.9pp），保持 4。
- 结构化分块复测：42 块 vs legacy 36；公平 A/B（min-score=0，文档级）hybrid R@3 92.3% vs 94.2%、MRR 0.861 vs 0.902、NDCG 0.867 vs 0.896，**仍无提升，保持默认关闭**。

### 1.2 文档标签与检索过滤（提交 `7254cac` → `1d59990`）

- pgvector 两表与 ES 增加 `domain` / `doc_type`；内置标签来自 `knowledge-base/metadata.yaml`；上传可选 `domain` / `docType`，默认 `general/upload`。
- 启动对 SUCCESS 内置文档只回填标签（pgvector UPDATE + ES `update_by_query`），不重导、不重新嵌入。
- `SearchFilter` 下推到 pgvector SQL WHERE 与 ES `bool.filter`；生产 `HybridRagSearchService` 读取 `retrieval.domain=ai_industry`；`/knowledge/benchmark` 默认不过滤，可显式传 `domain` / `docType`。
- 91 个定向测试全部通过。
- 设计/计划：`specs/2026-11-22-doc-metadata-filter-design.md`、`plans/2026-11-22-doc-metadata-filter.md`。

### 1.3 验收结果

- 标签分布：`ai_industry` 25 篇/26 块、`ai_agent` 1/2、`ai_product` 1/2、`ai_rag` 1/2、`engineering` 1/3、`general` 1/1（存量测试文档）。
- 无过滤基线：R@3 94.2% / R@5 100% 与改动前一致；P@3 35.3%–35.9%、MRR 0.787、NDCG 0.821–0.822，差异来自 top-5 名次抖动（S10 掉出 top-3），无 Recall 回归。
- `ai_industry` 过滤：52 题 top-5 **越域命中 0**；AI 产业单域题 top-3 命中 8/9，未命中的 S3 是既有难例（投融资/区域/人才文档抢位），命中均在域内。
- 生产 `/knowledge/search`：`Spring Boot` 查询为空；`rag` / `Tavily` 只返回 `ai_industry` 文档。

### 1.4 需要注意的点

1. **min-score 与 embedding 模型强绑定**：0.35 只对当前 `qwen3.7-text-embedding-flash` 有效；换模型先跑 `analyze_min_score.py` 重标定。
2. **标签与生产域必须匹配**：`metadata.yaml` 的 domain 与 `retrieval.domain` 不一致时生产查不到文档；缺失/非法 metadata 回退 `general/other`，启动摘要会告警。
3. **存量上传文档不参与内置回填**：列默认 `general/other`，已排除在生产域外；新上传未带标签为 `general/upload`。
4. **ES 里存量测试文档没有 domain 字段**（update_by_query 只覆盖内置文档），落在 missing 桶，属预期。
5. **P@3/MRR/NDCG 的小幅差异是名次抖动**，不是召回回归；以后对比优先看 R@3/R@5 与逐题命中。
6. `application.yaml` 仍有其他未提交运行配置（模型切换、timeoutMs、sectioned-enabled、upload-dir 等）；`vector-min-score`、`retrieval` 两行已提交。

## 2. 当前环境与基线

### 基础设施
- pgvector 容器 `orchestra` :5433：**30 篇 / 36 块**（5 篇 docx + 24 篇合成 md + 1 篇测试 md）。
- ES 8.13.4 :9201：`knowledge` 索引 36 条；health DOWN/503 是客户端 8.18.8 与服务端字段不兼容的已知问题，检索正常。
- Redis :6379 db=2。
- 应用 :8090 当前运行中（默认 legacy + min-score 0.35 + `retrieval.domain=ai_industry`）。

### 基线（52 题，块级 gold，legacy 36 块，min-score 0.35）

| 策略 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| hybrid | 94.2% | 100.0% | 35.3%–35.9% | 0.787 | 0.821–0.822 |
| vector | 92.3% | 92.3% | 35.3%–35.9% | 0.747 | 0.757–0.758 |
| es | 88.5% | 94.2% | 34.0% | 0.796 | 0.809 |
| rewrite（强制，评测专用） | 96.2% | 98.1% | 36.5%–37.2% | 0.780–0.793 | 0.814–0.823 |

`min-score=0` 对照：hybrid R@3 92.3% / R@5 96.2% / P@3 35.3% / MRR 0.762 / NDCG 0.789。
文档级（legacy 36，min-score 0.35）：hybrid R@3 96.2% / P@3 37.8% / MRR 0.925 / NDCG 0.924。

## 3. 下一项建议

1. **收尾：README 评测表同步**：README 仍写 hybrid R@3 98.1% 与 embedding-3，需按当前基线（R@3 94.2% / R@5 98.1% / P@3 35.9% / MRR 0.804 / NDCG 0.829）与 `qwen3.7-text-embedding-flash` 更新。
2. 可选：P1-1 prompt few-shot 调优、P1-3b RRF+精排加权融合、P1-2b 小块合并/父子双层；P2-1 的「按场景加权」需另立代码任务。
3. 清理 5 篇 gold 依赖文档只能在题库重写后做；标签方案已落地，不能直接删。

> P2-1 已完成：k=40/60/80 网格见 `docs/superpowers/P2_1_RRF_K.md`，三组均未达幅度，保持 k=60。Reviewer 旧文件 ID bug 已修复。可选项必要性评估与建议见 `docs/superpowers/RECALL_OPTIMIZATION_STATUS.md`。

## 4. 必备命令

```bash
# 基础设施
docker ps --format '{{.Names}}\t{{.Ports}}'          # 期望 orchestra :5433
curl -s http://127.0.0.1:9201/knowledge/_count        # 期望 36
"/d/Redis-x64-5.0.14.1/redis-cli.exe" -a 123456 ping  # PONG

# 应用
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m

# 基线校验
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/validate_questions.py
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/run_benchmark.py

# 按域隔离检查
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_4/check_domain_filter.py

# 带标签上传（domain/docType 可选，未传默认 general/upload）
curl -X POST http://localhost:8090/knowledge/upload \
  -F "file=@a.md" -F "domain=ai_industry" -F "docType=report"

# 两次结果对比
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_4/compare_runs.py <before.json> <after.json>

# 相似度分布（标定 min-score）
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_4/analyze_min_score.py

# 结构化复测（破坏性；做完必须恢复 legacy）
python -X utf8 benchmark/p1_2/reimport.py wipe
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m \
  -Dspring-boot.run.arguments=--xtfcg.rag.chunking.structured-enabled=true
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_2/reimport.py upload-test-doc
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_2/export_kb_chunks.py \
  http://127.0.0.1:9201 knowledge benchmark/p1_4/kb_chunks_structured.json
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_2/remap_gold.py \
  --old benchmark/p1_4/kb_chunks_before.json \
  --new benchmark/p1_4/kb_chunks_structured.json \
  --questions benchmark/p1_4/benchmark_questions_before.json \
  --out benchmark/benchmark_questions.json \
  --report benchmark/p1_4/structured_remap_report.json
# 复测结束恢复：wipe → 默认启动 → upload-test-doc → export → 题库还原
cp benchmark/p1_4/benchmark_questions_legacy.json benchmark/benchmark_questions.json
```

## 5. 已知陷阱

1. **min-score 与 embedding 模型强绑定**：0.35 只对当前 `qwen3.7-text-embedding-flash`（相似度中位数 gold 0.482 / 非 gold 0.283）有效；换模型先跑 `analyze_min_score.py` 重标定，不要直接沿用 0.35 或文档里的 0.75。
2. **应用运行时跑 Maven 测试会争用 `target` 导致卡住**：先停 :8090 对应 Java 进程，再跑 `./mvnw -Dtest=... test`；跑完再重启应用。
3. `reimport.py wipe` 是**破坏性**操作：清空 `knowledge_chunks`、删除 SUCCESS 导入记录、删除 ES `knowledge` 索引；执行前确认快照已备份。
4. 结构化复测会覆盖 `benchmark/benchmark_questions.json`；结束后必须从 `benchmark/p1_4/benchmark_questions_legacy.json` 还原，否则后续基线用的是重映射 gold。
5. `remap_gold.py` 用「同文档字符 3-gram 覆盖率 ≥3% 的前 3 块」重建 gold；gold 集合变大后块级 P@3 不可与 legacy 直接比，优先看文档级。
6. ES health 503 是已知字段不兼容，不代表检索不可用；以 benchmark 结果为准。
7. 24 篇合成文档当前随内置知识库启动导入；若不希望进入生产知识库，需移到 benchmark 专用目录并改走上传接口。
8. **标签与生产域必须匹配**：`metadata.yaml` 的 domain 与 `retrieval.domain` 不一致时，生产检索会查不到文档；缺失/非法 metadata 回退 `general/other`，启动摘要会告警。
9. **存量上传文档不参与内置回填**：列默认 `general/other`，已排除在生产域外；新上传未带标签为 `general/upload`。
10. `/knowledge/benchmark` 不传 `domain`/`docType` 时全库检索；传了才过滤，保持评测可比。
11. 只测受影响模块（见记忆 `targeted-tests-only`）；提交前必须经用户确认，用户自己 push。

## 6. 未提交/未跟踪

- `src/main/resources/application.yaml`：仅剩之前的运行配置（模型切换、timeoutMs、sectioned-enabled、upload-dir 等）；`vector-min-score=0.35`（`f9baaa3`）与 `retrieval.domain`（`1d59990`）已提交。
- `benchmark/p1_4/`：快照、结果、日志仍为未跟踪产物；脚本与 `check_domain_filter.py` 已提交。
- `README.md`、`docs/superpowers/STATUS.md`、`docs/superpowers/P1_2_CHUNKING.md`、`NEXT_SESSION_P1_2.md`：之前的未提交改动。
- `benchmark/p0_0/`、`p0_2/`（部分）、`p0_3/`（部分）、`p1_1/`、`p1_3/`、`p1_2/` 原始产物；`ws_research_capture.py`、`docs/index.html`、`REPAIR.md` 等。

## 7. 下次快速启动

```bash
# 1) 确认应用/数据库状态
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8090/actuator/health   # 503 属已知
curl -s http://127.0.0.1:9201/knowledge/_count                                    # 期望 36
docker exec orchestra psql -U postgres -d knowledge_db -c "select count(*) from knowledge_chunks;"

# 2) 跑基线对齐
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/run_benchmark.py
# 期望 hybrid R@3 94.2% / R@5 100% / P@3 35.3-35.9% / MRR 0.787 / NDCG 0.821-0.822

# 3) 按域隔离检查；生产 search 应只返回 AI 产业文档
PYTHONIOENCODING=utf-8 python -X utf8 benchmark/p1_4/check_domain_filter.py

# 4) 开始下一项：README 评测表同步（收尾）
```
