# -*- coding: utf-8 -*-
"""检索层评测脚本：hybrid / vector / es 三策略 × 18 题评测集 → Recall@k + 分题型统计。

用法:
    python benchmark/run_benchmark.py [base_url] [top_k]

依赖:
    仅标准库（urllib），无需 pip install。

流程:
    1. GET /knowledge/imports?size=100 建 fileName↔fileHash 映射（仅 SUCCESS）；
    2. 逐题 × 三策略调 /knowledge/benchmark?q=&strategy=&topK=；
    3. 命中判定：任一 top-k 结果的 fileHash 属于该题 gold 文档的 hash 集合；
    4. 输出总体 Recall@3/@5、分题型 Recall、每题命中明细（markdown，可直接贴 README/简历）。
"""
import json
import sys
import urllib.parse
import urllib.request
from pathlib import Path

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
TOP_K = int(sys.argv[2]) if len(sys.argv) > 2 else 5
STRATEGIES = ["hybrid", "vector", "es"]
BENCH_DIR = Path(__file__).resolve().parent
QUESTIONS = json.loads((BENCH_DIR / "benchmark_questions.json").read_text(encoding="utf-8"))
TYPE_LABELS = QUESTIONS["_meta"]["types"]


def http_get_json(path, params):
    url = f"{BASE}{path}?{urllib.parse.urlencode(params)}"
    with urllib.request.urlopen(url, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_file_hash_map():
    """/knowledge/imports → {fileName: fileHash}，只取导入成功的文档。"""
    mapping = {}
    for rec in http_get_json("/knowledge/imports", {"size": 100}):
        if rec.get("status", "").upper() == "SUCCESS":
            mapping[rec["fileName"]] = rec["fileHash"]
    return mapping


def hit_file_hashes(strategy, query, top_k):
    hits = http_get_json("/knowledge/benchmark",
                         {"q": query, "strategy": strategy, "topK": top_k})
    return [h["fileHash"] for h in hits]


def main():
    file_map = fetch_file_hash_map()
    missing = [d for d in QUESTIONS["_meta"]["docs"] if d not in file_map]
    if missing:
        print(f"[WARN] 以下 gold 文档未在导入记录中找到（hash 映射缺失，对应题目无法判定）: {missing}")
        sys.exit(1)

    # qid -> gold hash 集合
    gold_hashes = {q["id"]: {file_map[d] for d in q["gold"]} for q in QUESTIONS["questions"]}

    # results[qid][strategy] = (hits, gold)
    results = {q["id"]: {} for q in QUESTIONS["questions"]}
    for q in QUESTIONS["questions"]:
        for s in STRATEGIES:
            hits = hit_file_hashes(s, q["question"], TOP_K)
            results[q["id"]][s] = (hits, gold_hashes[q["id"]])
        print(f"  done {q['id']} {q['type']:<8} {q['question'][:24]}...", flush=True)

    # ---------- 汇总统计 ----------
    def recall_at(results_of, strategy, k):
        hit = miss = 0
        for q in QUESTIONS["questions"]:
            hits, gold = results_of[q["id"]][strategy]
            if set(hits[:k]) & gold:
                hit += 1
            else:
                miss += 1
        return hit / (hit + miss)

    lines = []
    lines.append(f"# 检索层评测结果（{len(QUESTIONS['questions'])} 题 × {len(STRATEGIES)} 策略，top-{TOP_K}）\n")
    lines.append("| 策略 | Recall@3 | Recall@5 |")
    lines.append("|---|---|---|")
    for s in STRATEGIES:
        lines.append(f"| {s} | {recall_at(results, s, 3):.0%} | {recall_at(results, s, TOP_K):.0%} |")
    lines.append("")

    lines.append("## 分题型 Recall@3\n")
    lines.append("| 题型 | 说明 | hybrid | vector | es |")
    lines.append("|---|---|---|---|---|")
    for t, desc in TYPE_LABELS.items():
        qs = [q for q in QUESTIONS["questions"] if q["type"] == t]
        row = [f"**{t}**", desc]
        for s in STRATEGIES:
            hit = sum(1 for q in qs if set(results[q["id"]][s][0][:3]) & results[q["id"]][s][1])
            row.append(f"{hit}/{len(qs)}")
        lines.append("| " + " | ".join(row) + " |")
    lines.append("")

    lines.append("## 逐题命中明细（√ = Recall@3 命中，k5 = 仅在 top-5 命中，× = 未命中）\n")
    lines.append("| 题号 | 题型 | 题目 | hybrid | vector | es |")
    lines.append("|---|---|---|---|---|---|")
    for q in QUESTIONS["questions"]:
        cells = []
        for s in STRATEGIES:
            hits, gold = results[q["id"]][s]
            mark = "√" if set(hits[:3]) & gold else ("k5" if set(hits[:TOP_K]) & gold else "×")
            # 命中的来源文件名（给评估者定位用）
            names = {h for h in hits[:TOP_K] if h in gold}
            cells.append(f"{mark} {len(names)}")
        lines.append(f"| {q['id']} | {q['type']} | {q['question'][:30]} | {cells[0]} | {cells[1]} | {cells[2]} |")
    lines.append("")

    out = BENCH_DIR / "benchmark_result.md"
    out.write_text("\n".join(lines), encoding="utf-8")
    print("\n已写入", out)
    print("=" * 80)
    for s in STRATEGIES:
        print(f"{s:<8} Recall@3 = {recall_at(results, s, 3):.0%}   Recall@{TOP_K} = {recall_at(results, s, TOP_K):.0%}")


if __name__ == "__main__":
    main()
