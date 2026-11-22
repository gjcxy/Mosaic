# P1-4 知识库噪声治理

> 日期：2026-11-22
> 分支：`refactor/memory-api-packages`（未 push）
> 状态：扩库、`vector-min-score` 定值、multiplier 4 vs 6、结构化分块复测、文档标签与检索过滤均已完成。

## 1. 扩库

- 新增 24 篇「AI 产业研究」同域合成文档，格式 md，位于 `src/main/resources/knowledge-base/`。
- 生成脚本：`benchmark/p1_4/generate_kb_docs.py`（可重复执行，`--force` 覆盖）。
- 主题覆盖：全球市场规模、AI 芯片、多模态评测、企业 Agent、合规备案、投融资、人才、区域集群、医疗、制造、金融、教育、具身智能、自动驾驶、AI PC、推理成本、厂商格局、开源模型、RAG 架构、数据治理、安全、创业融资、行业案例、2027 展望。
- 约束：新文档刻意避开 52 题的直接答案事实（产业规模 8000 亿、AI PC 30%、Agent +200%、PER-MAF 指标、Tavily 参数、Spring Boot 规范等），只做同域干扰项；每篇结尾标注为合成评测语料。
- 导入结果：**30 篇 / 36 块**（原 12 块 + 新增 24 块），ES `_count` 同步 36。新增文档按 SHA-256 增量导入，原 12 块 `chunkKey` 不变，题库 gold 无需重映射。
- 快照备份：`benchmark/p1_4/kb_chunks_before.json`、`benchmark/p1_4/benchmark_questions_before.json`；扩库后快照已写回 `benchmark/kb_chunks.json`。

## 2. 扩库后基线（52 题，块级 gold）

| 配置 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| legacy 12 块（旧） | 98.1% | 100.0% | 39.1% | 0.845 | 0.880 |
| 扩库 36 块，min-score=0 | 92.3% | 96.2% | 35.3% | 0.762 | 0.789 |
| 扩库 36 块，min-score=0.35 | **94.2%** | **100.0%** | **36.5%** | **0.789** | **0.824** |

扩库后噪声挤占明确，4 题回归：F10（Spring Boot 规范）、K3（论文编号）、K11（引用页码）、S3（投资方向），均被同域新文档挤出 top-3。

## 3. vector-min-score 定值

**0.75 不可行**。当前 embedding（qwen3.7-text-embedding-flash）相似度分布整体偏低：

| 分组 | 中位数 | P90 | 最大值 |
|---|---:|---:|---:|
| gold 块 | 0.482 | 0.592 | 0.660 |
| 非 gold 块 | 0.283 | 0.390 | 0.611 |

阈值 0.75 会清空整个向量通道。按数据分布，可比区间为 0.30–0.45。离线模拟（`benchmark/p1_4/simulate_min_score.py`）与真实 A/B 均指向 0.35：

| min-score | R@3 | R@5 | P@3 | MRR | NDCG |
|---|---:|---:|---:|---:|---:|
| 0.00 | 94.2%* | 96.2%* | 35.9%* | 0.763* | 0.790* |
| 0.32 | 96.2% | 98.1% | 36.5% | 0.773 | 0.802 |
| **0.35（实测）** | **94.2%** | **100.0%** | **36.5%** | **0.789** | **0.824** |
| 0.40 | 94.2% | 98.1% | 36.5% | 0.797 | 0.820 |

\* 模拟值；实测 min-score=0 为 92.3 / 96.2 / 35.3 / 0.762 / 0.789。模拟与实测差异来自 embedding 接口的微小抖动（近似并列名次会翻转），融合算法本身已逐位复现。

- 实测 0.35 连续两次结果完全一致；相对 min-score=0：R@3 +1.9pp、R@5 +3.8pp、MRR +0.027、NDCG +0.036。
- 代价：C2（混合检索融合方式）R@3 1→0，向量通道单独使用时 R@3 也下降；收益来自 RRF 中低分噪声减少。
- **该阈值依赖当前嵌入模型的相似度尺度，换 embedding 模型必须重新标定**。

## 4. multiplier 4 vs 6（均为 min-score=0.35）

| multiplier | R@3 | R@5 | P@3 | MRR | NDCG |
|---|---:|---:|---:|---:|---:|
| 4 | **94.2%** | 100.0% | **36.5%** | **0.789** | **0.824** |
| 6 | 92.3% | 100.0% | 35.9% | 0.787 | 0.822 |

6 无收益，K3 被更深候选挤出 top-3；**保持 4**。

## 5. 结构化分块复测（扩库后）

- 重导后 42 块（legacy 36 块）：5 篇 docx 各 3 块，24 篇 md 中 2 篇 2 块、其余 1 块。
- gold 重映射（`remap_gold.py`，3-gram 覆盖率 3%）：低置信 0 条；旧块拆成多块后 gold 集合变大，块级 P@3 不可与 legacy 直接比。
- 公平 A/B 统一 `vector-min-score=0`（结构化阈值需另标定，避免混淆），文档级指标：

| 策略 | 版本 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---|---:|---:|---:|---:|---:|
| hybrid | legacy | **94.2%** | 96.2% | 36.5% | **0.902** | **0.896** |
| hybrid | structured | 92.3% | 96.2% | **37.2%** | 0.861 | 0.867 |
| vector | legacy | **94.2%** | 94.2% | **36.5%** | **0.894** | **0.875** |
| vector | structured | 90.4% | 94.2% | 35.3% | 0.862 | 0.851 |
| es | legacy | 96.2% | **98.1%** | 38.5% | **0.911** | **0.906** |
| es | structured | 96.2% | 96.2% | 37.8% | 0.881 | 0.883 |

- min-score=0.35 下 structured 同样弱于 legacy（hybrid 文档级 R@3 96.2% 持平，MRR 0.885 vs 0.925，NDCG 0.886 vs 0.924）。
- structured 相似度分布：gold 中位数 0.438、最高 0.751；0.75 仅保留 1/164 个 gold 命中，进一步确认阈值不能照搬。
- **结论：扩库后 structured 仍无提升，保持默认关闭。**

## 6. 产物

- 脚本：`benchmark/p1_4/generate_kb_docs.py`、`analyze_min_score.py`、`simulate_min_score.py`、`compare_runs.py`
- 结果：`expanded_kb36_result_run2.{json,md}`、`minscore035_result_run2.{json,md}`、`mult6_result_run2.{json,md}`、`structured_result_run1.{json,md}`、`structured_ms0_result_run1.{json,md}`、`min_score_distribution.json`、`structured_min_score_distribution.json`、`min_score_simulation.json`、`channels_kb36.json`
- 对比：`structured_compare_report.md`、`structured_ms0_compare_report.md`
- 日志：`app_import.log`、`expanded_benchmark_run2.log`、`minscore035_run2.log`、`mult6_run2.log`、`structured_benchmark_run1.log`、`structured_ms0_run1.log`

## 8. 文档标签与检索过滤（已实现）

**提交**：`7254cac` → `e04f93f` 共 8 个提交；91 个定向测试通过。

**数据模型与来源**
- `knowledge_chunks` / `knowledge_import_record` / ES 索引增加 `domain` / `doc_type`；ES 为 keyword 字段。
- `knowledge-base/metadata.yaml`：24 篇新 md 默认 `ai_industry/report`；5 篇 docx 分别 `ai_agent/paper`、`ai_product/product`、`ai_rag/guide`、`engineering/spec`、`ai_industry/report`。
- 上传接口可选 `domain` / `docType`，默认 `general/upload`；非法值 400。

**回填与分布**
- 启动对 SUCCESS 内置文档只更新标签（pgvector UPDATE + ES `update_by_query`），不重导、不重新嵌入。
- 实测分布：`ai_industry` 25 篇/26 块、`ai_agent` 1/2、`ai_product` 1/2、`ai_rag` 1/2、`engineering` 1/3、`general` 1/1（存量测试文档走列默认）。
- ES 35 个块带 domain；存量测试文档（上传通道）不参与内置回填，落在 missing，属预期。

**检索过滤**
- `SearchFilter` 下推到 pgvector 的 SQL WHERE 与 ES 的 `bool.filter`；`HybridRetriever` 透传。
- 生产入口 `HybridRagSearchService` 读取 `xtfcg.rag.retrieval.domain=ai_industry`；`/knowledge/benchmark` 默认不过滤，可显式传 `domain` / `docType`。

**验收**
- 无过滤基线两次：R@3 94.2%、R@5 100%，与改动前完全一致；P@3 35.3%–35.9%、MRR 0.787、NDCG 0.821–0.822，差异来自 top-5 内部名次抖动（S10 掉出 top-3），无 Recall 回归。
- `ai_industry` 过滤：52 题 top-5 越域命中 **0**；AI 产业单域题 top-3 命中 **8/9**，未命中的 S3 是既有难例（投融资/区域/人才文档抢位），命中均在域内。
- 生产 `/knowledge/search`：`Spring Boot` 查询为空；`rag` / `Tavily` 只返回 `ai_industry` 文档。

## 9. 待办

1. 清理 5 篇 gold 依赖文档只能在题库重写后做（标签方案已落地）。
2. 新文档目前随内置知识库启动导入；若不希望进入生产知识库，可移到 benchmark 专用目录。
3. 生产域过滤依赖 `metadata.yaml` 与 `retrieval.domain` 一致；换 embedding 模型需重新标定 min-score。
