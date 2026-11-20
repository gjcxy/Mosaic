# -*- coding: utf-8 -*-
"""P0-3 离线回放：从 P0-0 应用日志提取真实 query，对比规则前后的词数分布与 Tavily 空响应率。

规则与 Java SearchQueryRules 对齐：≤8 词单条、>8 词均衡拆分（最多 3 条）、媒体名剥离。
输出：
- replay_results.json：逐条原始/生效 query 与 Tavily 结果
- noise_review.md：20 条代表性 query 的 top-5 对照表（留空「相关」列供人工标注）
"""
import json
import math
import os
import re
import statistics
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
APP_LOG = ROOT / "benchmark" / "p0_0" / "app_run.log"
OUT_DIR = Path(__file__).resolve().parent
TAVILY_URL = "https://api.tavily.com/search"
MAX_KEYWORDS = 8
MAX_SUB_QUERIES = 3
SAMPLE_SIZE = 20
TOP_N = 5

MEDIA_TERMS = {
    "36氪", "量子位", "机器之心", "虎嗅", "钛媒体", "澎湃", "澎湃新闻",
    "财新", "财新网", "第一财经", "界面", "界面新闻", "新浪科技", "腾讯科技",
    "网易科技", "凤凰网科技", "少数派", "知乎", "微博", "微信公众号",
    "新京报", "南方周末", "新华社", "人民网", "央视新闻", "央视网", "新华网",
    "中国新闻网", "科技日报", "财联社", "每日经济新闻", "经济观察报",
    "21世纪经济报道", "华尔街见闻", "金融时报", "纽约时报", "华盛顿邮报",
    "麻省理工科技评论", "路透社", "彭博", "彭博社", "techcrunch", "infoq",
}
EDGE_PUNCT = re.compile(r"^[\W_]+|[\W_]+$", re.UNICODE)


def extract_queries():
    """从 P0-0 应用日志（GBK）解析 searchWeb 调用参数，按出现顺序去重。"""
    text = APP_LOG.read_bytes().decode("gbk", errors="replace")
    queries = []
    for line in text.splitlines():
        if '"arguments" :' not in line:
            continue
        matched = re.search(r'"arguments" : "(.*)"\s*,?\s*$', line)
        if not matched:
            continue
        try:
            payload = json.loads(json.loads('"' + matched.group(1) + '"'))
        except Exception:
            continue
        if not isinstance(payload, dict):
            continue
        for action in payload.get("action", []):
            search = action.get("searchWeb") if isinstance(action, dict) else None
            if search and search.get("query"):
                queries.append(search["query"])
    return list(dict.fromkeys(queries))


def is_media(token):
    return EDGE_PUNCT.sub("", token).lower() in MEDIA_TERMS


def split(tokens):
    size = len(tokens)
    if size <= MAX_KEYWORDS:
        return [" ".join(tokens)]
    count = min(MAX_SUB_QUERIES, math.ceil(size / MAX_KEYWORDS))
    chunk = math.ceil(size / count)
    return [" ".join(tokens[i:i + chunk]) for i in range(0, size, chunk)]


def effective_queries(raw):
    tokens = raw.split()
    if not tokens:
        return []
    topic = [token for token in tokens if not is_media(token)]
    return split(topic or tokens)


def tavily(query, key):
    payload = json.dumps({"api_key": key, "query": query, "max_results": TOP_N}).encode()
    for attempt in range(3):
        try:
            request = urllib.request.Request(
                TAVILY_URL, data=payload, headers={"Content-Type": "application/json"}, method="POST")
            with urllib.request.urlopen(request, timeout=30) as response:
                data = json.loads(response.read().decode("utf-8"))
            results = data.get("results") or []
            return {"results": [{"title": r.get("title", ""), "url": r.get("url", ""),
                                 "content": (r.get("content") or "")[:300]} for r in results]}
        except urllib.error.HTTPError as e:
            if e.code in (429, 500, 502, 503, 504) and attempt < 2:
                time.sleep(2 * (attempt + 1))
                continue
            return {"error": f"HTTP {e.code}"}
        except Exception as e:
            return {"error": f"{type(e).__name__}: {e}"}
        finally:
            time.sleep(0.25)
    return {"error": "retry exhausted"}


def select_samples(queries):
    """全部 >8 词 query + 其余按固定步长抽样，凑满 20 条（保持原顺序）。"""
    long_queries = [q for q in queries if len(q.split()) > MAX_KEYWORDS]
    rest = [q for q in queries if q not in set(long_queries)]
    need = max(0, SAMPLE_SIZE - len(long_queries))
    step = max(1, len(rest) // need) if need else 1
    picked = set(long_queries) | set(rest[::step][:need])
    return [q for q in queries if q in picked]


def merge_results(calls):
    """轮转合并：各子 query 的第 1 名、第 2 名…交替进入，避免首条子 query 独占 top-k。"""
    merged, seen = [], set()
    result_lists = [call.get("results") or [] for call in calls]
    max_size = max((len(results) for results in result_lists), default=0)
    for rank in range(max_size):
        for results in result_lists:
            if rank >= len(results):
                continue
            result = results[rank]
            key = result["url"] or result["title"]
            if key in seen:
                continue
            seen.add(key)
            merged.append(result)
            if len(merged) >= TOP_N:
                return merged
    return merged


def fmt_table(results):
    if not results:
        return "_无结果_\n"
    lines = ["| # | 标题 | URL | 相关(√/×) |", "|---|---|---|---|"]
    for i, result in enumerate(results, 1):
        title = result.get("title", "").replace("|", "/")
        url = result.get("url", "").replace("|", "/")
        lines.append(f"| {i} | {title} | {url} |  |")
    return "\n".join(lines) + "\n"


def main():
    key = os.environ.get("TAVILY_API_KEY", "")
    if not key:
        raise SystemExit("TAVILY_API_KEY 未设置")
    queries = extract_queries()
    if not queries:
        raise SystemExit(f"未从 {APP_LOG} 解析到 query")
    samples = select_samples(queries)

    word_counts = [len(q.split()) for q in queries]
    details = []
    for index, raw in enumerate(samples, 1):
        effective = effective_queries(raw)
        raw_call = tavily(raw, key)
        normalized_calls = [tavily(q, key) for q in effective]
        raw_results = raw_call.get("results") or []
        normalized_merged = merge_results(normalized_calls)
        raw_empty = "error" not in raw_call and not raw_results
        raw_error = "error" in raw_call
        normalized_all_empty = all("error" not in c and not (c.get("results") or [])
                                   for c in normalized_calls)
        normalized_any_error = any("error" in c for c in normalized_calls)
        details.append({
            "id": f"Q{index:02d}",
            "raw": raw,
            "rawWords": len(raw.split()),
            "effective": effective,
            "effectiveWords": [len(q.split()) for q in effective],
            "rawResults": raw_results,
            "rawError": raw_call.get("error"),
            "normalizedCalls": normalized_calls,
            "normalizedMerged": normalized_merged,
            "rawEmpty": raw_empty,
            "rawErrorFlag": raw_error,
            "normalizedAllEmpty": normalized_all_empty,
            "normalizedAnyError": normalized_any_error,
        })
        print(f"  {index:02d}/{len(samples)} raw={len(raw_results)} "
              f"effective={len(effective)} merged={len(normalized_merged)} {raw[:30]}", flush=True)

    split_queries = sum(1 for q in queries if len(effective_queries(q)) > 1)
    media_queries = sum(1 for q in queries if any(is_media(t) for t in q.split()))
    max_effective = max((len(eff.split()) for raw in queries for eff in effective_queries(raw)),
                        default=0)
    raw_empty = sum(d["rawEmpty"] for d in details)
    raw_errors = sum(d["rawErrorFlag"] for d in details)
    normalized_empty = sum(d["normalizedAllEmpty"] for d in details)
    normalized_errors = sum(d["normalizedAnyError"] for d in details)
    summary = {
        "sourceQueries": len(queries),
        "sampleSize": len(samples),
        "originalWords": {
            "min": min(word_counts), "median": statistics.median(word_counts),
            "mean": round(statistics.mean(word_counts), 2), "max": max(word_counts),
            "over8": sum(1 for n in word_counts if n > MAX_KEYWORDS),
            "over15": sum(1 for n in word_counts if n > 15),
        },
        "ruleEffect": {
            "splitQueries": split_queries,
            "mediaQueries": media_queries,
            "maxEffectiveWords": max_effective,
        },
        "tavily": {
            "rawEmpty": raw_empty,
            "rawErrors": raw_errors,
            "normalizedAllEmpty": normalized_empty,
            "normalizedErrors": normalized_errors,
            "rawEmptyRate": round(raw_empty / len(samples), 3),
            "normalizedEmptyRate": round(normalized_empty / len(samples), 3),
        },
        "samples": details,
    }
    (OUT_DIR / "replay_results.json").write_text(
        json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")

    lines = ["# P0-3 人工标注表（20 条 P0-0 query）\n",
             "> 逐条对比规则前/后 top-5，请在「相关(√/×)」列标注是否与 query 主题相关；",
             "> 噪声率 = 无关命中数 / 总命中数。规则后为多条生效 query 的合并去重结果。\n"]
    for detail in details:
        lines.append(f"## {detail['id']}（原始 {detail['rawWords']} 词 → 生效 {len(detail['effective'])} 条）\n")
        lines.append(f"- 原始 query: `{detail['raw']}`")
        lines.append(f"- 生效 query: " + "；".join(f"`{q}`" for q in detail["effective"]))
        lines.append("\n**规则前 top-5**\n")
        lines.append(fmt_table(detail["rawResults"]))
        lines.append("**规则后 top-5（合并去重）**\n")
        lines.append(fmt_table(detail["normalizedMerged"]))
    (OUT_DIR / "noise_review.md").write_text("\n".join(lines), encoding="utf-8")

    print("\n" + json.dumps({k: summary[k] for k in ("sourceQueries", "sampleSize", "originalWords",
                                                     "ruleEffect", "tavily")},
                            ensure_ascii=False))


if __name__ == "__main__":
    main()
