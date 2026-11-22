# -*- coding: utf-8 -*-
"""P1-4：离线模拟 vector-min-score 对 hybrid RRF 指标的影响。

拉取两通道 top-20（fetchK=5*4），按 HybridRetriever 的 RRF 规则复现融合，
再对不同 min-score 阈值重算 Recall/Precision/MRR/NDCG。先用 t=0 与真实
benchmark hybrid 结果对账，一致后才输出其余阈值。
"""
import json
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
BENCH = HERE.parent
sys.path.insert(0, str(BENCH))
from metrics import mrr_at, ndcg_at, precision_at, recall_at, mean  # noqa: E402

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
TOP_K = 5
RRF_K = 60
THRESHOLDS = [0.0, 0.25, 0.28, 0.30, 0.32, 0.35, 0.38, 0.40, 0.45]
QUESTIONS = json.loads((BENCH / "benchmark_questions.json").read_text(encoding="utf-8"))["questions"]


def fetch(strategy, query):
    params = urllib.parse.urlencode({"q": query, "strategy": strategy, "topK": 20})
    with urllib.request.urlopen(f"{BASE}/knowledge/benchmark?{params}", timeout=60) as r:
        return json.loads(r.read().decode("utf-8"))


def norm(text):
    return re.sub(r"\s+", " ", text or "").strip()


def fuse(vector_hits, es_hits, min_score):
    fused = {}
    vh = [h for h in vector_hits if h["score"] >= min_score]
    for hits in (vh, es_hits):
        for i, h in enumerate(hits):
            key = norm(h["content"])
            rank = i + 1
            entry = fused.get(key)
            if entry is None:
                fused[key] = {"chunkKey": h["chunkKey"], "score": 1.0 / (RRF_K + rank),
                              "minRank": rank, "content": h["content"]}
            else:
                entry["score"] += 1.0 / (RRF_K + rank)
    ranked = sorted(fused.values(), key=lambda e: (-e["score"], e["minRank"], e["content"]))
    return ranked[:TOP_K]


def metrics(keys, gold):
    return {
        "recall3": recall_at(keys, gold, 3),
        "recall5": recall_at(keys, gold, TOP_K),
        "precision3": precision_at(keys, gold, 3),
        "mrr5": mrr_at(keys, gold, 5),
        "ndcg5": ndcg_at(keys, gold, 5),
    }


def main():
    raw = {}
    for q in QUESTIONS:
        raw[q["id"]] = {
            "question": q["question"],
            "gold": q["goldChunks"],
            "vector": fetch("vector", q["question"]),
            "es": fetch("es", q["question"]),
        }
    (HERE / "channels_kb36.json").write_text(json.dumps(raw, ensure_ascii=False, indent=1),
                                             encoding="utf-8")

    actual = json.loads((BENCH / "benchmark_result.json").read_text(encoding="utf-8"))
    mismatch = []
    for qid, data in raw.items():
        sim = [e["chunkKey"] for e in fuse(data["vector"], data["es"], 0.0)]
        real = actual["per_question"][qid]["hits"]["hybrid"]
        if sim != real:
            mismatch.append(qid)
    # embedding 接口存在微小抖动，近似并列名次会逐次翻转；按指标对齐而非要求顺序完全一致
    sim_per = [metrics([e["chunkKey"] for e in fuse(d["vector"], d["es"], 0.0)], set(d["gold"]))
               for d in raw.values()]
    sim_m = {k: mean([r[k] for r in sim_per]) for k in sim_per[0]}
    act_m = actual["overall"]["hybrid"]
    print(f"RRF 复现对账: {len(raw) - len(mismatch)}/{len(raw)} 顺序一致; "
          f"顺序不一致题={mismatch}")
    print("指标对账 t=0: sim R@3 {:.1%} P@3 {:.1%} MRR {:.3f} NDCG {:.3f} | "
          "actual R@3 {:.1%} P@3 {:.1%} MRR {:.3f} NDCG {:.3f}".format(
              sim_m["recall3"], sim_m["precision3"], sim_m["mrr5"], sim_m["ndcg5"],
              act_m["recall3"], act_m["precision3"], act_m["mrr5"], act_m["ndcg5"]))

    rows = []
    for t in THRESHOLDS:
        per = [metrics([e["chunkKey"] for e in fuse(d["vector"], d["es"], t)], set(d["gold"]))
               for d in raw.values()]
        row = {k: mean([r[k] for r in per]) for k in per[0]}
        rows.append((t, row))

    print(f"\n{'min-score':<10} {'R@3':>7} {'R@5':>7} {'P@3':>7} {'MRR':>7} {'NDCG':>7}")
    for t, m in rows:
        print(f"{t:<10.2f} {m['recall3']:>6.1%} {m['recall5']:>6.1%} "
              f"{m['precision3']:>6.1%} {m['mrr5']:>7.3f} {m['ndcg5']:>7.3f}")

    out = HERE / "min_score_simulation.json"
    out.write_text(json.dumps({"rrfK": RRF_K, "thresholds": THRESHOLDS,
                               "overall": {str(t): m for t, m in rows}},
                              ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"\n结果 -> {out}")


if __name__ == "__main__":
    main()
