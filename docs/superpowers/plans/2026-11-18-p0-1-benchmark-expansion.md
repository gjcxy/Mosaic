# P0-1 检索基准扩展 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把检索基准从 18 题文档级 gold 扩展为 50-80 题、块级 gold，并输出 Recall / Precision@3 / MRR@5 的分策略、分题型、分难例指标，且两次运行结果一致。

**Architecture:** 检索命中结构增加与 ES `_id` 一致的 `chunkKey`（`fileHash_chunkIndex`），`/knowledge/benchmark` 原样透出；Python 侧把指标计算抽成可单测的 `metrics.py`，`run_benchmark.py` 负责取数、分层汇总和写 `benchmark_result.md/json`；题库由 chunk 清单人工出题，校验脚本强制题量、类型、难例与 gold 格式。

**Tech Stack:** Java 17 / Spring Boot 3.5 / spring-ai-alibaba；JUnit 5 + Mockito + AssertJ；Python 3 标准库（urllib、unittest、json）。

## Global Constraints

- **每次 commit 前必须经用户确认**（用户规则）；本计划中的 commit 步骤执行时先暂停请求确认，不自动提交。
- 只跑受影响模块的定向测试（`./mvnw -Dtest=... test`），不跑全量 `mvn test`。
- Python 脚本仅使用标准库，不引入第三方依赖。
- `chunkKey` 固定格式：`fileHash + "_" + chunkIndex`，与 `EsDocumentStore` 的 `_id` 一致。
- 题量 50-80；5 类题型每类 ≥10；四类难例（paraphrase/multi_hop/time/negation）各 ≥5。
- 每题必须有文档级 `gold` 和至少 1 个块级 `goldChunks`；`goldChunks` 的 fileHash 必须属于 `gold` 文档。
- 基线快照固定为当前 5 篇内置文档 + `es_dual_write_test.md` 噪声块；题库中不把 `es_dual_write_test.md` 作为 gold。
- 不提交 `benchmark/p0_0/` 原始日志、`application.yaml` 运行配置；本计划只提交代码、题库、校验/评测脚本与报告，除非用户另行确认。

---

## File Structure

| 文件 | 责任 |
|---|---|
| `src/main/java/.../rag/store/PgVectorRepository.java` | 向量命中增加 `chunkIndex` |
| `src/main/java/.../rag/retrieval/EsRagSearchService.java` | 全文命中增加 `chunkIndex` |
| `src/main/java/.../rag/retrieval/HybridRetriever.java` | 融合命中增加 `chunkKey`，跨通道去重保留块标识 |
| `src/main/java/.../controller/KnowledgeController.java` | `/knowledge/benchmark` 透出 `chunkKey` |
| `src/test/java/.../rag/store/PgVectorRepositoryTest.java` | 向量 chunkIndex 单测 |
| `src/test/java/.../rag/retrieval/EsRagSearchServiceTest.java` | 全文 chunkIndex 单测 |
| `src/test/java/.../rag/retrieval/HybridRetrieverTest.java` | chunkKey 融合/去重单测 |
| `src/test/java/.../controller/KnowledgeControllerBenchmarkTest.java` | benchmark 端点三策略 chunkKey 单测 |
| `benchmark/metrics.py` | 纯指标函数（Recall/Precision/MRR） |
| `benchmark/test_metrics.py` | 指标函数单测 |
| `benchmark/validate_questions.py` | 题库数量/字段/gold 校验 |
| `benchmark/benchmark_questions.json` | 扩到 50 题的题库（保留原 18 题） |
| `benchmark/kb_chunks.json` | 当前知识库 12 个 chunk 的快照（标注用） |
| `benchmark/run_benchmark.py` | 取数、分层汇总、写 md/json |
| `benchmark/benchmark_result.md` / `.json` | 评测结果 |
| `docs/superpowers/P0_1_BENCHMARK.md` | P0-1 报告与验收 |

---

### Task 1: 向量命中暴露 chunkIndex

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepository.java:185-205,330`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/store/PgVectorRepositoryTest.java`

**Interfaces:**
- Produces: `VectorHit(String sourceName, String fileHash, int chunkIndex, String text, double score)`

- [ ] **Step 1: 写失败测试**

在 `PgVectorRepositoryTest.searchSimilarBuildsSqlWithMinScoreInWhereAndReturnsHits` 中：

```java
// SQL 断言增加 chunk_index
assertThat(sql)
        .contains("SELECT source_name, file_hash, chunk_index, content, 1 - (embedding <=> ?::vector) AS score")
        .contains("WHERE 1 - (embedding <=> ?::vector) >= ?")
        .contains("ORDER BY embedding <=> ?::vector LIMIT ?");
// RowMapper stub 增加 chunk_index
when(rs.getInt("chunk_index")).thenReturn(2);
// 命中断言增加 chunkIndex
assertThat(hits.get(0).chunkIndex()).isEqualTo(2);
```

- [ ] **Step 2: 运行测试确认失败**

```bash
./mvnw -Dtest=PgVectorRepositoryTest test
```

Expected: COMPILATION ERROR（`VectorHit` 没有 `chunkIndex()`，构造参数不匹配）。

- [ ] **Step 3: 最小实现**

`PgVectorRepository.searchSimilar` 的 SELECT 改为：

```java
var sql = StrUtil.format("""
        SELECT source_name, file_hash, chunk_index, content, 1 - (embedding <=> ?::vector) AS score
        FROM {} WHERE 1 - (embedding <=> ?::vector) >= ?
        ORDER BY embedding <=> ?::vector LIMIT ?""", TABLE_CHUNKS);
return jdbcTemplate.query(sql, (rs, i) -> new VectorHit(
        rs.getString("source_name"), rs.getString("file_hash"),
        rs.getInt("chunk_index"), rs.getString("content"), rs.getDouble("score")),
        lit, lit, minScore, lit, topK);
```

record 改为：

```java
public record VectorHit(String sourceName, String fileHash, int chunkIndex,
                        String text, double score) {
}
```

- [ ] **Step 4: 运行测试确认通过**

```bash
./mvnw -Dtest=PgVectorRepositoryTest test
```

Expected: `Tests run: 3, Failures: 0, Errors: 0`（以实际用例数为准）。

---

### Task 2: 全文命中暴露 chunkIndex

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/EsRagSearchService.java:64-87`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/EsRagSearchServiceTest.java`

**Interfaces:**
- Produces: `FullTextHit(String title, String fileHash, int chunkIndex, String content, double score)`

- [ ] **Step 1: 写失败测试**

把 `EsRagSearchServiceTest.hit` 的 source 改为包含 `chunk_index`：

```java
private static Hit<Map<String, Object>> hit(String title, String content, Double score) {
    @SuppressWarnings("unchecked")
    Hit<Map<String, Object>> hit = mock(Hit.class);
    when(hit.source()).thenReturn(Map.of(
            "title", title, "content", content, "file_hash", "hash-a", "chunk_index", 2));
    when(hit.score()).thenReturn(score);
    return hit;
}
```

在 `searchHitsReturnsStructuredHits` 增加：

```java
assertThat(hits.get(0).chunkIndex()).isEqualTo(2);
assertThat(hits.get(0).fileHash()).isEqualTo("hash-a");
```

- [ ] **Step 2: 运行测试确认失败**

```bash
./mvnw -Dtest=EsRagSearchServiceTest test
```

Expected: COMPILATION ERROR（`FullTextHit` 无 `chunkIndex()`）。

- [ ] **Step 3: 最小实现**

在 `searchHits` 循环中解析：

```java
var chunkIndex = chunkIndexOf(source);
results.add(new FullTextHit(title, fileHash, chunkIndex, content,
        hit.score() == null ? 0.0 : hit.score()));
```

新增私有方法：

```java
private static int chunkIndexOf(Map<String, Object> source) {
    var raw = source.get("chunk_index");
    if (raw instanceof Number number) {
        return number.intValue();
    }
    if (raw == null) {
        return -1;
    }
    try {
        return Integer.parseInt(raw.toString());
    } catch (NumberFormatException e) {
        return -1;
    }
}
```

record 改为：

```java
public record FullTextHit(String title, String fileHash, int chunkIndex,
                          String content, double score) {
}
```

- [ ] **Step 4: 运行测试确认通过**

```bash
./mvnw -Dtest=EsRagSearchServiceTest test
```

Expected: PASS。

---

### Task 3: 融合命中与 benchmark 端点透出 chunkKey

**Files:**
- Modify: `src/main/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRetriever.java:70-104,151`
- Modify: `src/main/java/com/xtfcg/orchestraresearch/controller/KnowledgeController.java:96-118`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRetrieverTest.java`
- Test: `src/test/java/com/xtfcg/orchestraresearch/rag/retrieval/HybridRagSearchServiceTest.java`
- Create: `src/test/java/com/xtfcg/orchestraresearch/controller/KnowledgeControllerBenchmarkTest.java`

**Interfaces:**
- Produces: `HybridRetriever.chunkKey(String fileHash, int chunkIndex)`
- Produces: `RetrievalHit(String title, String fileHash, String chunkKey, String content, double score)`
- Produces: `BenchmarkHit(String fileHash, String title, String content, double score, String chunkKey)`

- [ ] **Step 1: 写失败测试**

`HybridRetrieverTest` 的 helper 增加 chunkIndex：

```java
private static PgVectorRepository.VectorHit vectorHit(String text) {
    return new PgVectorRepository.VectorHit("向量来源.docx", "hash-v", 2, text, 0.9);
}

private static EsRagSearchService.FullTextHit fullTextHit(String content) {
    return new EsRagSearchService.FullTextHit("全文标题", "hash-f", 1, content, 8.0);
}
```

在 `rrfFusesChannelsAndDedupesAcrossChannels` 增加：

```java
assertThat(hits.get(0).chunkKey()).isEqualTo("hash-v_2");
```

`HybridRagSearchServiceTest` 的 `RetrievalHit` 构造改为：

```java
new HybridRetriever.RetrievalHit("来源.docx", "hash-1", "hash-1_0", "内容块", 0.5)
```

新建 `KnowledgeControllerBenchmarkTest`：

```java
package com.xtfcg.orchestraresearch.controller;

import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.ingest.KnowledgeImportService;
import com.xtfcg.orchestraresearch.rag.retrieval.EsRagSearchService;
import com.xtfcg.orchestraresearch.rag.retrieval.HybridRetriever;
import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KnowledgeControllerBenchmarkTest {

    private final KnowledgeImportService importService = mock(KnowledgeImportService.class);
    private final RagSearchService ragSearchService = mock(RagSearchService.class);
    private final HybridRetriever hybridRetriever = mock(HybridRetriever.class);
    private final PgVectorRepository pgVectorRepository = mock(PgVectorRepository.class);
    private final EsRagSearchService esRagSearchService = mock(EsRagSearchService.class);
    private final EmbeddingService embeddingService = mock(EmbeddingService.class);
    private final RagProperties ragProperties = new RagProperties();
    private final KnowledgeController controller = new KnowledgeController(
            importService, ragSearchService, hybridRetriever, pgVectorRepository,
            esRagSearchService, embeddingService, ragProperties);

    @Test
    void vectorBenchmarkExposesChunkKey() {
        when(pgVectorRepository.isAvailable()).thenReturn(true);
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(pgVectorRepository.searchSimilar(any(), anyInt(), anyDouble())).thenReturn(
                List.of(new PgVectorRepository.VectorHit("a.docx", "hash-a", 2, "内容", 0.9)));

        var hits = controller.benchmark("q", "vector", 3);

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_2");
    }

    @Test
    void esBenchmarkExposesChunkKey() {
        when(esRagSearchService.searchHits("q", 3)).thenReturn(
                List.of(new EsRagSearchService.FullTextHit("a.docx", "hash-a", 1, "内容", 8.0)));

        var hits = controller.benchmark("q", "es", 3);

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_1");
    }

    @Test
    void hybridBenchmarkExposesChunkKey() {
        when(hybridRetriever.retrieve("q", 3)).thenReturn(
                List.of(new HybridRetriever.RetrievalHit("a.docx", "hash-a", "hash-a_0", "内容", 0.5)));

        var hits = controller.benchmark("q", "hybrid", 3);

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_0");
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

```bash
./mvnw -Dtest='HybridRetrieverTest,HybridRagSearchServiceTest,KnowledgeControllerBenchmarkTest' test
```

Expected: COMPILATION ERROR（record 构造参数不匹配/`chunkKey()` 不存在）。

- [ ] **Step 3: 最小实现**

`HybridRetriever` 增加：

```java
public static String chunkKey(String fileHash, int chunkIndex) {
    return fileHash + "_" + chunkIndex;
}
```

`merge` 增加 `int chunkIndex`，`RrfEntry` 增加 `chunkKey`：

```java
private static void merge(Map<String, RrfEntry> fused, String fileHash, int chunkIndex,
                          String content, String title, int rank, int k) {
    var key = normalize(content);
    var entry = fused.get(key);
    if (entry == null) {
        fused.put(key, new RrfEntry(title, fileHash, chunkKey(fileHash, chunkIndex),
                content, 1.0 / (k + rank), rank));
    } else {
        entry.score += 1.0 / (k + rank);
    }
}
```

调用点：

```java
merge(fused, hit.fileHash(), hit.chunkIndex(), hit.text(), hit.sourceName(), i + 1, k);
merge(fused, hit.fileHash(), hit.chunkIndex(), hit.content(), hit.title(), i + 1, k);
```

映射：

```java
.map(e -> new RetrievalHit(e.title, e.fileHash, e.chunkKey, e.content, e.score))
```

`RrfEntry` 增加 `private final String chunkKey;`，构造参数同步；record 改为：

```java
public record RetrievalHit(String title, String fileHash, String chunkKey,
                           String content, double score) {
}
```

`KnowledgeController.BenchmarkHit` 改为五字段，并在三个映射分支追加：

```java
HybridRetriever.chunkKey(h.fileHash(), h.chunkIndex())
```

record：

```java
public record BenchmarkHit(String fileHash, String title, String content,
                           double score, String chunkKey) {
}
```

> 注意：同一内容在向量与全文通道都命中时，`merge` 保留首个通道的 `chunkKey`；两通道的 `fileHash` 应一致，若不一致说明分块快照不同，评测前需重建索引。

- [ ] **Step 4: 运行测试确认通过**

```bash
./mvnw -Dtest='HybridRetrieverTest,HybridRagSearchServiceTest,KnowledgeControllerBenchmarkTest,PgVectorRepositoryTest,EsRagSearchServiceTest' test
```

Expected: 全部 PASS。

---

### Task 4: 指标模块与单测

**Files:**
- Create: `benchmark/metrics.py`
- Create: `benchmark/test_metrics.py`

**Interfaces:**
- Produces: `recall_at(ranked: list[str], gold: set[str], k: int) -> float`
- Produces: `precision_at(ranked: list[str], gold: set[str], k: int) -> float`
- Produces: `mrr_at(ranked: list[str], gold: set[str], k: int) -> float`
- Produces: `mean(values: list[float]) -> float`

- [ ] **Step 1: 写失败测试**

`benchmark/test_metrics.py`：

```python
# -*- coding: utf-8 -*-
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from metrics import mean, mrr_at, precision_at, recall_at


class MetricsTest(unittest.TestCase):
    def test_recall_at_hits_gold_within_k(self):
        ranked = ["x", "g1", "y"]
        self.assertEqual(1.0, recall_at(ranked, {"g1"}, 3))
        self.assertEqual(0.0, recall_at(ranked, {"g1"}, 1))

    def test_precision_at_uses_fixed_k_denominator(self):
        ranked = ["g1", "x", "g2"]
        self.assertAlmostEqual(2 / 3, precision_at(ranked, {"g1", "g2"}, 3))

    def test_mrr_at_returns_reciprocal_rank_of_first_gold(self):
        self.assertAlmostEqual(0.5, mrr_at(["x", "g1", "g2"], {"g1", "g2"}, 5))
        self.assertEqual(0.0, mrr_at(["x", "y"], {"g1"}, 5))

    def test_mean_handles_empty(self):
        self.assertEqual(0.0, mean([]))
        self.assertAlmostEqual(0.5, mean([0.0, 1.0]))


if __name__ == "__main__":
    unittest.main()
```

- [ ] **Step 2: 运行测试确认失败**

```bash
python -m unittest discover -s benchmark -p "test_*.py"
```

Expected: `ModuleNotFoundError: No module named 'metrics'`。

- [ ] **Step 3: 最小实现**

`benchmark/metrics.py`：

```python
# -*- coding: utf-8 -*-
"""检索指标：Recall@k、Precision@k、MRR@k。ranked/gold 均为 chunkKey 或文档 hash 列表/集合。"""


def recall_at(ranked, gold, k):
    return 1.0 if any(item in gold for item in ranked[:k]) else 0.0


def precision_at(ranked, gold, k):
    if k <= 0:
        return 0.0
    return sum(1 for item in ranked[:k] if item in gold) / k


def mrr_at(ranked, gold, k):
    for rank, item in enumerate(ranked[:k], 1):
        if item in gold:
            return 1.0 / rank
    return 0.0


def mean(values):
    return sum(values) / len(values) if values else 0.0
```

- [ ] **Step 4: 运行测试确认通过**

```bash
python -m unittest discover -s benchmark -p "test_*.py"
```

Expected: `Ran 4 tests ... OK`。

---

### Task 5: 题库扩展与校验

**Files:**
- Create: `benchmark/kb_chunks.json`
- Modify: `benchmark/benchmark_questions.json`
- Create: `benchmark/validate_questions.py`

**Interfaces:**
- Produces: `_meta.docs` (5 个 gold 文档), `_meta.types` (5 类), `_meta.hard_cases` (4 类)
- Produces: 每题字段 `id/question/gold/goldChunks/type/hardCase`

**Step 1: 导出当前 12 个 chunk**

执行（容器名以 `docker ps` 为准）：

```bash
docker exec orchestra psql -U postgres -d knowledge_db -c \
  "COPY (SELECT file_hash, chunk_index, source_name, content FROM knowledge_chunks ORDER BY file_hash, chunk_index) TO STDOUT WITH (FORMAT csv, HEADER true)" \
  > benchmark/kb_chunks.csv
python - <<'PY'
import csv, json
rows = list(csv.DictReader(open('benchmark/kb_chunks.csv', encoding='utf-8')))
out = [{**r, "chunkKey": f"{r['file_hash']}_{r['chunk_index']}"} for r in rows]
json.dump({"_meta": {"count": len(out)}, "chunks": out},
          open('benchmark/kb_chunks.json', 'w', encoding='utf-8'),
          ensure_ascii=False, indent=2)
print(len(out), "chunks")
PY
```

Expected: `12 chunks`（5 篇内置文档 11 块 + `es_dual_write_test.md` 1 块）。

**Step 2: 题库 schema**

`benchmark_questions.json` 增加 `_meta.hard_cases`：

```json
{
  "paraphrase": "同义/换说法：问题用词与文档原文差异大",
  "multi_hop": "多跳：需要跨 2 个文档/块拼接答案",
  "time": "时间限定：答案带 2025/2026 等时间约束",
  "negation": "否定/排除：问“下列哪项不是/除外”"
}
```

每题新增字段：

```json
{
  "id": "F7",
  "question": "……",
  "gold": ["AI_industry_trend_2026.docx"],
  "goldChunks": ["08acfca607c487604bcc56adda14cb295b43a7c0b0216ccf43f52de0f85f6474_1"],
  "type": "fact",
  "hardCase": ["time"]
}
```

- `goldChunks` 必须是 `kb_chunks.json` 中存在的 `chunkKey`；`gold` 必须包含该 chunk 的 `source_name`。
- 原 18 题全部保留，补充 `goldChunks` 与 `hardCase`（可为空数组）。
- 新增题按下列配额（共 50 题；可到 80，但先以 50 交付）：

| 题型 | 原题 | 新增 | 目标 |
|---|---:|---:|---:|
| fact | 6 | 4 | 10 |
| concept | 3 | 7 | 10 |
| keyword | 3 | 7 | 10 |
| semantic | 3 | 7 | 10 |
| cross | 3 | 7 | 10 |

| 难例 | 目标 | 分配建议 |
|---|---:|---|
| paraphrase | ≥5 | S1-S3 + 新增 semantic 题中至少 2 题 |
| multi_hop | ≥5 | X1-X3 + 新增 cross 题中至少 2 题 |
| time | ≥5 | F1、C3、S3 + 新增题中至少 2 题 |
| negation | ≥5 | 新增 5 题（题干明确“不是/除外”） |

出题约束：
- 每题只针对 1 个 chunk（cross 题可 2 个），问题必须能由该 chunk 内容回答。
- 禁止把 `es_dual_write_test.md` 作为 gold；它继续作为噪声块。
- 5 篇文档都要覆盖；单篇文档至少 6 题。
- 原文事实数字必须与 chunk 内容一致（出题后对照 `kb_chunks.json` 复核）。

**Step 3: 校验脚本**

`benchmark/validate_questions.py`：

```python
# -*- coding: utf-8 -*-
"""题库校验：题量、题型、难例、gold 文档与 chunkGold 格式/归属。"""
import json
import re
import sys
from pathlib import Path

BENCH = Path(__file__).resolve().parent
QUESTIONS = json.loads((BENCH / "benchmark_questions.json").read_text(encoding="utf-8"))
CHUNKS = json.loads((BENCH / "kb_chunks.json").read_text(encoding="utf-8"))
CHUNK_KEYS = {c["chunkKey"]: c["source_name"] for c in CHUNKS["chunks"]}
CHUNK_KEY_RE = re.compile(r"^[0-9a-f]{64}_\d+$")


def fail(msg):
    print("[FAIL]", msg)
    sys.exit(1)


def main():
    qs = QUESTIONS["questions"]
    meta = QUESTIONS["_meta"]
    types = set(meta["types"])
    hard_cases = set(meta["hard_cases"])
    docs = set(meta["docs"])

    if not 50 <= len(qs) <= 80:
        fail(f"题量 {len(qs)} 不在 50-80")
    ids = [q["id"] for q in qs]
    if len(ids) != len(set(ids)):
        fail("题目 id 重复")

    type_counts = {t: 0 for t in types}
    hard_counts = {h: 0 for h in hard_cases}
    for q in qs:
        if not q.get("question"):
            fail(f"{q['id']} 缺 question")
        if q.get("type") not in types:
            fail(f"{q['id']} 未知题型 {q.get('type')}")
        type_counts[q["type"]] += 1
        gold = q.get("gold") or []
        if not gold or not set(gold) <= docs:
            fail(f"{q['id']} gold 文档非法: {gold}")
        chunks = q.get("goldChunks") or []
        if not chunks:
            fail(f"{q['id']} 缺 goldChunks")
        for ck in chunks:
            if not CHUNK_KEY_RE.match(ck):
                fail(f"{q['id']} chunkKey 格式非法: {ck}")
            if ck not in CHUNK_KEYS:
                fail(f"{q['id']} chunkKey 不在知识库快照: {ck}")
            if CHUNK_KEYS[ck] not in gold:
                fail(f"{q['id']} chunkKey {ck} 的文档不在 gold")
        for h in q.get("hardCase") or []:
            if h not in hard_cases:
                fail(f"{q['id']} 未知 hardCase {h}")
            hard_counts[h] += 1

    for t, n in type_counts.items():
        if n < 10:
            fail(f"题型 {t} 只有 {n} 题（需 >=10）")
    for h, n in hard_counts.items():
        if n < 5:
            fail(f"难例 {h} 只有 {n} 题（需 >=5）")

    print(f"OK questions={len(qs)} types={type_counts} hard_cases={hard_counts}")


if __name__ == "__main__":
    main()
```

- [ ] **Step 4: 运行校验，确认失败**

```bash
python benchmark/validate_questions.py
```

Expected: `[FAIL] 题量 18 不在 50-80`。

- [ ] **Step 5: 扩题并跑校验通过**

按 Step 2 配额把题库扩到 50 题，补充原 18 题的 `goldChunks`，再运行：

```bash
python benchmark/validate_questions.py
```

Expected: `OK questions=50 types={'fact': 10, 'concept': 10, 'keyword': 10, 'semantic': 10, 'cross': 10} hard_cases={'paraphrase': ..., 'multi_hop': ..., 'time': ..., 'negation': ...}`（各 ≥5）。

---

### Task 6: 评测脚本升级与验收运行

**Files:**
- Modify: `benchmark/run_benchmark.py`
- Modify: `benchmark/benchmark_result.md`
- Create: `benchmark/benchmark_result.json`

**Interfaces:**
- Consumes: `/knowledge/benchmark` 返回 `fileHash/title/content/score/chunkKey`
- Consumes: `/knowledge/imports` 返回 `fileName/fileHash/status`
- Produces: `benchmark_result.md`、`benchmark_result.json`

- [ ] **Step 1: 改写 `run_benchmark.py`**

完整实现（覆盖原文件）：

```python
# -*- coding: utf-8 -*-
"""检索层评测：hybrid/vector/es × 题库 → Recall/Precision/MRR，分题型与难例。"""
import json
import sys
import urllib.parse
import urllib.request
from collections import defaultdict
from pathlib import Path

from metrics import mrr_at, precision_at, recall_at, mean

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
TOP_K = int(sys.argv[2]) if len(sys.argv) > 2 else 5
STRATEGIES = ["hybrid", "vector", "es"]
BENCH_DIR = Path(__file__).resolve().parent
QUESTIONS = json.loads((BENCH_DIR / "benchmark_questions.json").read_text(encoding="utf-8"))
TYPE_LABELS = QUESTIONS["_meta"]["types"]
HARD_LABELS = QUESTIONS["_meta"]["hard_cases"]


def http_get_json(path, params):
    url = f"{BASE}{path}?{urllib.parse.urlencode(params)}"
    with urllib.request.urlopen(url, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_file_hash_map():
    mapping = {}
    for rec in http_get_json("/knowledge/imports", {"size": 100}):
        if rec.get("status", "").upper() == "SUCCESS":
            mapping[rec["fileName"]] = rec["fileHash"]
    return mapping


def fetch_hits(strategy, query, top_k):
    return http_get_json("/knowledge/benchmark",
                         {"q": query, "strategy": strategy, "topK": top_k})


def metrics_for(qid, strategy, results):
    hits = results[qid][strategy]
    keys = [h["chunkKey"] for h in hits]
    gold = set(results[qid]["goldChunks"])
    return {
        "recall3": recall_at(keys, gold, 3),
        "recall5": recall_at(keys, gold, TOP_K),
        "precision3": precision_at(keys, gold, 3),
        "mrr5": mrr_at(keys, gold, 5),
    }


def aggregate(qids, strategy, results):
    rows = [metrics_for(q, strategy, results) for q in qids]
    return {k: mean([r[k] for r in rows]) for k in ("recall3", "recall5", "precision3", "mrr5")}


def fmt(value):
    return f"{value:.1%}"


def main():
    file_map = fetch_file_hash_map()
    missing = [d for d in QUESTIONS["_meta"]["docs"] if d not in file_map]
    if missing:
        print(f"[WARN] gold 文档未导入: {missing}")
        sys.exit(1)

    results = {}
    for q in QUESTIONS["questions"]:
        qid = q["id"]
        results[qid] = {"goldChunks": q["goldChunks"]}
        for s in STRATEGIES:
            results[qid][s] = fetch_hits(s, q["question"], TOP_K)
        print(f"  done {qid} {q['type']:<8} {q['question'][:24]}...", flush=True)

    qids = [q["id"] for q in QUESTIONS["questions"]]
    all_metrics = {s: aggregate(qids, s, results) for s in STRATEGIES}

    by_type = {}
    for t in TYPE_LABELS:
        tq = [q["id"] for q in QUESTIONS["questions"] if q["type"] == t]
        by_type[t] = {s: aggregate(tq, s, results) for s in STRATEGIES}

    by_hard = {}
    for h in HARD_LABELS:
        hq = [q["id"] for q in QUESTIONS["questions"] if h in (q.get("hardCase") or [])]
        by_hard[h] = {s: aggregate(hq, s, results) for s in STRATEGIES}

    # 非饱和检查：三策略都不在 Recall@3 命中的题数
    nonsaturated = 0
    for q in QUESTIONS["questions"]:
        if not any(metrics_for(q["id"], s, results)["recall3"] for s in STRATEGIES):
            nonsaturated += 1

    lines = []
    lines.append(f"# 检索层评测结果（{len(qids)} 题 × {len(STRATEGIES)} 策略，top-{TOP_K}）\n")
    lines.append("## 总体（块级 gold）\n")
    lines.append("| 策略 | Recall@3 | Recall@5 | Precision@3 | MRR@5 |")
    lines.append("|---|---:|---:|---:|---:|")
    for s in STRATEGIES:
        m = all_metrics[s]
        lines.append(f"| {s} | {fmt(m['recall3'])} | {fmt(m['recall5'])} | {fmt(m['precision3'])} | {m['mrr5']:.3f} |")
    lines.append("")
    lines.append("## 分题型 Recall@3 / Precision@3 / MRR@5\n")
    lines.append("| 题型 | hybrid | vector | es |")
    lines.append("|---|---|---|---|")
    for t in TYPE_LABELS:
        cells = [f"{fmt(by_type[t][s]['recall3'])} / {fmt(by_type[t][s]['precision3'])} / {by_type[t][s]['mrr5']:.3f}"
                 for s in STRATEGIES]
        lines.append(f"| {t} | " + " | ".join(cells) + " |")
    lines.append("")
    lines.append("## 分难例 Recall@3 / Precision@3 / MRR@5\n")
    lines.append("| 难例 | hybrid | vector | es |")
    lines.append("|---|---|---|---|")
    for h in HARD_LABELS:
        cells = [f"{fmt(by_hard[h][s]['recall3'])} / {fmt(by_hard[h][s]['precision3'])} / {by_hard[h][s]['mrr5']:.3f}"
                 for s in STRATEGIES]
        lines.append(f"| {h} | " + " | ".join(cells) + " |")
    lines.append("")
    lines.append("## 逐题明细（√=Recall@3 块级命中，k5=仅 top-5 命中，×=未命中）\n")
    lines.append("| 题号 | 题型 | 难例 | 题目 | hybrid | vector | es |")
    lines.append("|---|---|---|---|---|---|---|")
    for q in QUESTIONS["questions"]:
        cells = []
        for s in STRATEGIES:
            m = metrics_for(q["id"], s, results)
            mark = "√" if m["recall3"] else ("k5" if m["recall5"] else "×")
            cells.append(f"{mark} P={m['precision3']:.2f} R={m['mrr5']:.2f}")
        hard = ",".join(q.get("hardCase") or []) or "-"
        lines.append(f"| {q['id']} | {q['type']} | {hard} | {q['question'][:30]} | "
                     + " | ".join(cells) + " |")
    lines.append("")
    lines.append(f"非饱和题（三策略均未 Recall@3 命中）：**{nonsaturated}** 道")

    (BENCH_DIR / "benchmark_result.md").write_text("\n".join(lines), encoding="utf-8")
    snapshot = {
        "meta": {
            "questions": len(qids),
            "top_k": TOP_K,
            "strategies": STRATEGIES,
            "kb": file_map,
            "nonsaturated_questions": nonsaturated,
        },
        "overall": all_metrics,
        "by_type": by_type,
        "by_hard_case": by_hard,
        "per_question": {
            q["id"]: {
                "type": q["type"],
                "hardCase": q.get("hardCase") or [],
                "goldChunks": q["goldChunks"],
                "hits": {s: [h["chunkKey"] for h in results[q["id"]][s]] for s in STRATEGIES},
                "metrics": {s: metrics_for(q["id"], s, results) for s in STRATEGIES},
            } for q in QUESTIONS["questions"]
        },
    }
    (BENCH_DIR / "benchmark_result.json").write_text(
        json.dumps(snapshot, ensure_ascii=False, indent=2), encoding="utf-8")
    print("\n已写入 benchmark_result.md / benchmark_result.json")
    print(f"non-saturated={nonsaturated}")
    for s in STRATEGIES:
        m = all_metrics[s]
        print(f"{s:<8} Recall@3={fmt(m['recall3'])} Precision@3={fmt(m['precision3'])} MRR@5={m['mrr5']:.3f}")


if __name__ == "__main__":
    main()
```

- [ ] **Step 2: 重启应用使 chunkKey 生效**

```bash
# 停掉当前 8090 进程后
./mvnw spring-boot:run -Dspring-boot.run.jvmArguments=-Xmx1024m
```

Expected: 应用启动，`/knowledge/benchmark?q=...&strategy=hybrid` 返回体含 `chunkKey`。

- [ ] **Step 3: 跑单测与题库校验**

```bash
python -m unittest discover -s benchmark -p "test_*.py"
python benchmark/validate_questions.py
```

Expected: 指标单测 OK；题库校验 OK。

- [ ] **Step 4: 跑两次评测并比对**

```bash
python benchmark/run_benchmark.py
cp benchmark/benchmark_result.json benchmark/benchmark_result_run1.json
python benchmark/run_benchmark.py
diff -u benchmark/benchmark_result_run1.json benchmark/benchmark_result.json
```

Expected: diff 为空，两次结果一致；`benchmark_result.md` 有总体/题型/难例/逐题表。

- [ ] **Step 5: 验收**

检查：
- `meta.questions` 在 50-80；
- 题型计数各 ≥10（校验脚本已保证）；
- 难例计数各 ≥5（校验脚本已保证）；
- `nonsaturated_questions >= 5`；
- `benchmark_result.md` 中 hybrid/vector/es 三策略的 Recall@3 不再全为 100%。

---

### Task 7: 文档与提交

**Files:**
- Create: `docs/superpowers/P0_1_BENCHMARK.md`
- Modify: `README.md`（仅“检索层评测”表格与说明；若与用户当前未提交改动冲突，先请求确认）
- Modify: `docs/superpowers/STATUS.md`（如该文件仍用于记录优化进度）

- [ ] **Step 1: 写 P0-1 报告**

至少包含：
- 题库规模/题型/难例分布；
- 块级 gold 规则与 chunkKey 格式；
- 三策略总体 + 分题型 + 分难例指标；
- 两次运行一致的证据；
- 非饱和题数；
- 与旧 18 题文档级指标的差异说明（不可直接比较）。

- [ ] **Step 2: 更新 README 评测表**

把现有 18 题 Recall 表替换为新 50 题四指标表；保留“融合通道补位”的结论或按新数据改写。

- [ ] **Step 3: 定向测试与最终检查**

```bash
./mvnw -Dtest='PgVectorRepositoryTest,EsRagSearchServiceTest,HybridRetrieverTest,HybridRagSearchServiceTest,KnowledgeControllerBenchmarkTest' test
python -m unittest discover -s benchmark -p "test_*.py"
python benchmark/validate_questions.py
```

Expected: 全部 PASS / OK。

- [ ] **Step 4: 请求用户确认后提交**

建议拆两次提交（或合并，按用户偏好）：
```bash
# 1) 后端 chunkKey
git add src/main/java/.../PgVectorRepository.java src/main/java/.../EsRagSearchService.java \
        src/main/java/.../HybridRetriever.java src/main/java/.../KnowledgeController.java \
        src/test/java/.../PgVectorRepositoryTest.java src/test/java/.../EsRagSearchServiceTest.java \
        src/test/java/.../HybridRetrieverTest.java src/test/java/.../HybridRagSearchServiceTest.java \
        src/test/java/.../KnowledgeControllerBenchmarkTest.java
git commit -m "feat(rag): 检索命中透出块级 chunkKey"

# 2) 题库与评测
git add benchmark/metrics.py benchmark/test_metrics.py benchmark/validate_questions.py \
        benchmark/benchmark_questions.json benchmark/kb_chunks.json \
        benchmark/run_benchmark.py benchmark/benchmark_result.md benchmark/benchmark_result.json \
        docs/superpowers/P0_1_BENCHMARK.md README.md
git commit -m "test(benchmark): 扩展 50 题块级评测与 Precision/MRR"
```

**执行时先暂停，等用户确认提交信息与文件范围。**

---

## Self-Review

- **Spec coverage:** 题量/题型/难例 → Task 5 校验；块级 gold → Task 1-5；Precision/MRR → Task 4/6；分层指标 → Task 6；两次运行一致 → Task 6 Step 4；非饱和 → Task 6 Step 5；报告 → Task 7。
- **Placeholder scan:** 代码/测试/命令均为可执行内容；题库文本需在 Task 5 按配额人工出题，校验脚本强制所有硬性条件。
- **Type consistency:** `chunkKey = fileHash_chunkIndex` 在 Java 三个命中记录、控制器、Python gold 中一致；`RetrievalHit` 五字段顺序在测试/实现中一致；`metrics.py` 的四个函数名在 runner 中一致。
