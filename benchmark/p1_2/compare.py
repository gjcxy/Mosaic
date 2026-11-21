# -*- coding: utf-8 -*-
"""对比 legacy/structured 的文档级与块级指标。"""
import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from metrics import mean, mrr_at, ndcg_at, precision_at, recall_at  # noqa: E402

STRATEGIES = ["hybrid", "rewrite", "vector", "es"]


def hash_to_source(chunks_doc):
    return {c["file_hash"]: c["source_name"] for c in chunks_doc["chunks"]}


def doc_keys(hit_keys, mapping):
    """按首次出现去重文档，避免同一文档多块在 top-k 中重复计分。"""
    docs = []
    seen = set()
    for key in hit_keys:
        source = mapping.get(key.rsplit("_", 1)[0])
        if source and source not in seen:
            seen.add(source)
            docs.append(source)
    return docs


def doc_metrics(hit_docs, gold_docs, top_k=3):
    gold = set(gold_docs)
    keys = list(hit_docs)
    return {
        "recall3": recall_at(keys, gold, 3),
        "recall5": recall_at(keys, gold, 5),
        "precision3": precision_at(keys, gold, 3),
        "mrr5": mrr_at(keys, gold, 5),
        "ndcg5": ndcg_at(keys, gold, 5),
    }


def evaluate(result_doc, chunks_doc):
    mapping = hash_to_source(chunks_doc)
    out = {}
    for strategy in STRATEGIES:
        rows = []
        for item in result_doc["per_question"].values():
            # gold 文档由 goldChunks 经快照反推，结果 JSON 本身不存 gold 文档
            gold_docs = {mapping[key.rsplit("_", 1)[0]]
                         for key in item["goldChunks"] if key.rsplit("_", 1)[0] in mapping}
            rows.append(doc_metrics(doc_keys(item["hits"][strategy], mapping), gold_docs))
        out[strategy] = {key: mean([row[key] for row in rows]) for key in rows[0]}
    return out


def fmt(value):
    return f"{value:.1%}"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--legacy-result", required=True)
    parser.add_argument("--legacy-chunks", required=True)
    parser.add_argument("--structured-result", required=True)
    parser.add_argument("--structured-chunks", required=True)
    parser.add_argument("--out", required=True)
    args = parser.parse_args()

    legacy = evaluate(json.loads(Path(args.legacy_result).read_text(encoding="utf-8")),
                      json.loads(Path(args.legacy_chunks).read_text(encoding="utf-8")))
    structured = evaluate(json.loads(Path(args.structured_result).read_text(encoding="utf-8")),
                          json.loads(Path(args.structured_chunks).read_text(encoding="utf-8")))

    lines = ["# P1-2 文档级指标对比（legacy vs structured）\n",
             "| 策略 | 版本 | R@3 | R@5 | P@3 | MRR@5 | NDCG@5 |",
             "|---|---|---:|---:|---:|---:|---:|"]
    for strategy in STRATEGIES:
        for name, data in (("legacy", legacy), ("structured", structured)):
            metrics = data[strategy]
            lines.append(f"| {strategy} | {name} | {fmt(metrics['recall3'])} | "
                         f"{fmt(metrics['recall5'])} | {fmt(metrics['precision3'])} | "
                         f"{metrics['mrr5']:.3f} | {metrics['ndcg5']:.3f} |")
    Path(args.out).write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
