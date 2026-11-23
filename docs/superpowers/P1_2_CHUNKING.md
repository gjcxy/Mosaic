# P1-2 分块策略优化报告（2026-11-22）

> 分支：`refactor/memory-api-packages`；提交 `b1a8ad4`（未 push）
> 结论：**结构化分块已实现并通过单测，但 A/B 相对 legacy 文档级指标无提升（K11 一题回归），默认保持关闭**。代码、开关、测试与快照全部保留，等 P1-4 扩库后再评估。
> 下一项入口：`docs/superpowers/NEXT_SESSION_P1_4.md`。

---

## 一、实现内容

| 项 | 实现 |
|---|---|
| 分块器 | 新增 `StructuredChunker`：标题/代码围栏/表格/列表/段落解析 → 标题栈章节 → 章节内贪心装填 → 超长块按表格行/列表项/句子/硬切递归下降 |
| 标题路径 | 每块带 `heading`（如 `# 文档 > ## 2. 核心功能模块 > ### 2.1`）；同父级叶子小节可合并 |
| 嵌入前缀 | `xtfcg.rag.chunking.heading-in-embedding=true` 时向量文本为 `heading + "\n" + content`，`content` 保持原样 |
| 重叠 | 仅同章节内相邻块；按整句回退，总量 ≤ overlap |
| 未闭合围栏 | 围栏标记数为奇数时整篇放弃围栏保护，避免后续标题被当代码；孤立 ``` 标记行丢弃 |
| 存储 | pgvector `knowledge_chunks.heading` 列；ES `heading` 字段并纳入 `multiMatch` |
| 输出 | heading 非空时 `[文档] 标题` + `[章节] 路径` + 正文；为空保持旧格式 |
| 开关 | `xtfcg.rag.chunking.structured-enabled`，默认 `false`；关闭时 legacy 输出逐字节一致 |

定向单测 76 个通过（含 `StructuredChunkerTest` 9 个、`TextChunkerTest` 10 个），Python 辅助脚本 4 个通过。

## 二、A/B 方法

1. legacy 基线：原 12 块，`benchmark/p1_2/baseline_legacy_result.*`。
2. `benchmark/p1_2/reimport.py wipe` 清空 pgvector 块/成功记录并删除 ES 索引；内置文档启动时重导，`upload-test-doc` 重传测试文档。
3. structured 开启重导：16 块（5 篇内置 + 测试文档）。
4. `export_kb_chunks.py` 从 ES 导出新 `benchmark/kb_chunks.json`；`remap_gold.py` 按同文档字符 3-gram 覆盖率 ≥3% 的前 3 块重建 `goldChunks`，0 条低置信；`validate_questions.py` 通过。
5. 52 题 × 4 策略重跑。

**可比性说明**：块级指标因 gold 重映射不可直接与 legacy 比较；主指标取**文档级**（命中 chunkKey → source_name，按首次出现去重文档后计算）。

**最终状态复核**：A/B 结束后已清库并以默认配置重导，运行库恢复 legacy 12 块（pgvector 12 / ES 12）；`python benchmark/run_benchmark.py` 复核 hybrid 98.1% / 39.1% / MRR 0.845 / NDCG 0.880，与改动前基线一致。

## 三、结果

### 3.1 文档级（主指标）

| 策略 | 版本 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---|---:|---:|---:|---:|---:|
| hybrid | legacy | 100.0% | 100.0% | 41.0% | 0.958 | 0.966 |
| hybrid | structured | 98.1% | 98.1% | 40.4% | 0.958 | 0.961 |
| vector | legacy | 96.2% | 96.2% | 39.1% | 0.952 | 0.944 |
| vector | structured | 96.2% | 98.1% | 38.5% | 0.966 | 0.953 |
| es | legacy | 100.0% | 100.0% | 40.4% | 0.990 | 0.989 |
| es | structured | 100.0% | 100.0% | 41.0% | 0.958 | 0.966 |
| rewrite | legacy | 100.0% | 100.0% | 41.0% | 0.958 | 0.966 |
| rewrite | structured | 98.1% | 100.0% | 40.4% | 0.954 | 0.962 |

- 预设绝对阈值（hybrid R@3 ≥98.1%、NDCG ≥0.880、MRR ≥0.845）均达到。
- 相对 legacy：hybrid R@3 -1.9pp、P@3 -0.6pp、NDCG -0.005，MRR 持平；唯一文档级回归题 **K11**（引用格式页码范围）。
- K11 原因：引用格式被拆成 142 字小块（`## 关键词`），ES 排第 4、向量排第 5+，RRF 跨通道票数被稀释；legacy 的 323 字块同时包含「与本研究的关系 + 引用格式」，排名更高。

### 3.2 块级（structured 新基线，勿与 legacy 直接比较）

| 策略 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| hybrid | 96.2% | 96.2% | 78.2% | 0.946 | 0.871 |
| vector | 96.2% | 96.2% | 81.4% | 0.956 | 0.904 |
| es | 100.0% | 100.0% | 62.2% | 0.958 | 0.780 |

块级 P@3 偏高是因为重映射后 gold 集合变大（每题 2-6 块），分母仍固定 3；不能解读为 precision 提升。

### 3.3 分块统计

| 版本 | 块数 | 文档数 | 带 heading | 长度 min/median/max |
|---|---:|---:|---:|---:|
| legacy | 12 | 6 | 0 | 323 / 678 / 793 |
| structured | 16 | 6 | 16 | 102 / 474 / 796 |

## 四、结论与后续

- **默认关闭**：结构化分块在当前 6 篇小语料上与 legacy 文档级基本平手，且 K11 一题回归；没有足够理由改变默认行为。
- 保留能力：开关、代码、单测、`benchmark/p1_2/structured_*` 快照与结果可用于后续扩库复测。
- 后续建议：
  1. P1-4 扩库到 ≥30 篇后，用 `benchmark/p1_2/` 脚本重跑 structured A/B；小语料下文档级指标已饱和，难以体现分块收益。
  2. 若要解决 K11 类「小尾块被 RRF 稀释」，可考虑小块与上一节合并（允许略超 chunkSize 后重切）或父子双层检索，属于 P1-2b。
  3. `page` 元数据未实现（docx/txt/md 无可靠页码），留给 PDF 解析阶段。

## 五、复跑命令

```bash
# 重导（当前默认 legacy）
python -X utf8 benchmark/p1_2/reimport.py wipe
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m
python -X utf8 benchmark/p1_2/reimport.py upload-test-doc

# structured A/B
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m \
  -Dspring-boot.run.arguments=--xtfcg.rag.chunking.structured-enabled=true
python -X utf8 benchmark/p1_2/export_kb_chunks.py
python -X utf8 benchmark/p1_2/remap_gold.py \
  --old benchmark/p1_2/kb_chunks_before.json \
  --new benchmark/kb_chunks.json \
  --questions benchmark/p1_2/benchmark_questions_before.json \
  --out benchmark/benchmark_questions.json \
  --report benchmark/p1_2/remap_report.json
python benchmark/run_benchmark.py
python -X utf8 benchmark/p1_2/compare.py \
  --legacy-result benchmark/p1_2/baseline_legacy_result.json \
  --legacy-chunks benchmark/p1_2/kb_chunks_before.json \
  --structured-result benchmark/p1_2/structured_result.json \
  --structured-chunks benchmark/p1_2/structured_kb_chunks.json \
  --out benchmark/p1_2/compare_report.md
```

> 复跑前先备份/恢复 `benchmark/kb_chunks.json` 与 `benchmark/benchmark_questions.json`；structured 产物已存于 `benchmark/p1_2/`。
