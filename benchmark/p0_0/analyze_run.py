"""P0-0 基线分析：解析应用日志 + WebSocket 采集 + Langfuse 观测，输出 markdown 指标片段。

用法:
    python -I analyze_run.py --log app_run.log --capture capture.jsonl \
        [--langfuse new_trace_raw.json] [--old old_trace_summary.json] [--out analysis.md]
"""
import argparse
import json
import re
import statistics
import sys
from collections import Counter, defaultdict

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ANSI = re.compile(r"\x1b\[[0-9;]*m")
BLOCK = re.compile(r"(?m)(?=^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+\d{2}:\d{2}\s)")
LOGGER = re.compile(r"\]\s+([\w.$]+)\s+:\s?(.*)", re.S)
THREAD = re.compile(r"---\s+\[[^\]]+\]\s+\[([^\]]*)\]")
STEP = re.compile(r"step:(\d+),tokenCount:(\d+)")
GW = re.compile(
    r"role=(\S+) candidate=(\S+) attempt=(\d+) stream=(\w+) latencyMs=(\d+) outcome=(\w+)")
WEB_Q = re.compile(r'searchWeb=\{"query":"((?:[^"\\]|\\.)*)"')
KB_Q = re.compile(r'searchKnowledgeBase=\{"query":"((?:[^"\\]|\\.)*)"(?:,"topK":(\d+))?')
GEN = re.compile(r'generateNext=\{"agent":"([^"]+)","subTask":"((?:[^"\\]|\\.)*)","maxStep":(\d+)')
KB_HIT = re.compile(r"知识库检索完成 query=(.*?) 命中(\d+)条")
KB_REQ = re.compile(r"知识库检索 query=(.*?) topK=(\d+)")
SEARCH_FOUND = re.compile(r"搜索关键词\[(.*?)\]共找到(\d+)条结果（最多展示(\d+)条）")


def read_log(path):
    raw = open(path, "rb").read()
    text = None
    for enc in ("utf-8", "gbk", "gb18030"):
        try:
            text = raw.decode(enc)
            break
        except UnicodeDecodeError:
            continue
    if text is None:
        text = raw.decode("utf-8", "replace")
    return ANSI.sub("", text)


def unescape(s):
    try:
        return json.loads('"' + s + '"')
    except Exception:
        return s


def jaccard(a, b):
    ta = set(re.findall(r"\w+", a.lower()))
    tb = set(re.findall(r"\w+", b.lower()))
    if not ta or not tb:
        return 0.0
    return len(ta & tb) / len(ta | tb)


def parse_log(text):
    out = {
        "steps": [],            # (thread, step, cumulative tokens)
        "web_queries": [],      # (thread, query)
        "kb_queries": [],       # (thread, query, topK)
        "kb_hits": [],          # (thread, query, hits)
        "generate_next": [],    # (thread, agent, sub_task, max_step)
        "obs_sizes": [],
        "search_found": [],     # (query, found, shown)
        "finish_reasons": Counter(),
        "gateway": Counter(),   # (role, candidate, outcome) -> count
        "gateway_latency": defaultdict(float),
        "errors": Counter(),
        "agent_steps": Counter(),
        "segments": [],         # (thread, max cumulative tokens)
    }
    current = {}
    for block in BLOCK.split(text):
        if not block.strip():
            continue
        m = LOGGER.search(block)
        if not m:
            continue
        logger, msg = m.group(1), m.group(2)
        thread_m = THREAD.search(block)
        thread = thread_m.group(1) if thread_m else "?"

        if logger.endswith("ReActBaseAgent"):
            if STEP.search(msg):
                s = STEP.search(msg)
                step, cum = int(s.group(1)), int(s.group(2))
                out["steps"].append((thread, step, cum))
                if step == 1:
                    if thread in current:
                        out["segments"].append((thread, current[thread]))
                    current[thread] = cum
                else:
                    current[thread] = max(current.get(thread, 0), cum)
            if "finishReason:" in msg:
                fr = msg.split("finishReason:", 1)[1].split()[0:1]
                if fr:
                    out["finish_reasons"][fr[0]] += 1
            if "action:[" in msg:
                for q in WEB_Q.findall(msg):
                    out["web_queries"].append((thread, unescape(q)))
                for q, topk in KB_Q.findall(msg):
                    out["kb_queries"].append((thread, unescape(q), int(topk) if topk else None))
                for agent, sub, mx in GEN.findall(msg):
                    out["generate_next"].append((thread, agent, unescape(sub), int(mx)))
            if "obs:" in msg:
                obs = msg.split("obs:", 1)[1]
                out["obs_sizes"].append(len(obs))
                for q, found, shown in SEARCH_FOUND.findall(obs):
                    out["search_found"].append((unescape(q), int(found), int(shown)))
        if logger.endswith("RagTool"):
            mh = KB_HIT.search(msg)
            if mh:
                out["kb_hits"].append((thread, mh.group(1), int(mh.group(2))))
        if logger.endswith("LlmCallLogger"):
            mg = GW.search(msg)
            if mg:
                role, cand, attempt, stream, latency, outcome = mg.groups()
                out["gateway"][(role, cand, outcome)] += 1
                out["gateway_latency"][(role, cand)] += int(latency)

        if "网络搜索失败" in msg:
            out["errors"]["网络搜索失败"] += 1
        if "网络搜索无响应" in msg:
            out["errors"]["网络搜索无响应"] += 1
        if "未搜索到任何结果" in msg:
            out["errors"]["未搜索到任何结果"] += 1
        if "NullPointerException" in msg:
            out["errors"]["NullPointerException"] += 1
        if "EmbeddingException" in msg:
            out["errors"]["EmbeddingException"] += 1
        if logger.endswith("ReActBaseAgent") and "action:[" in msg:
            # 每个 action 步骤计数，便于看各 Agent 实际消耗步数
            out["agent_steps"][thread] += 1

    for thread, cum in current.items():
        out["segments"].append((thread, cum))
    return out


def query_stats(queries):
    by_thread = defaultdict(list)
    for thread, q in queries:
        by_thread[thread].append(q)
    total = len(queries)
    dup = 0
    for thread, qs in by_thread.items():
        seen = []
        for q in qs:
            if any(jaccard(q, prev) >= 0.8 for prev in seen):
                dup += 1
            seen.append(q)
    lens = [len(q.split()) for _, q in queries]
    return {
        "total": total,
        "duplicates": dup,
        "duplicate_ratio": (dup / total) if total else 0.0,
        "median_words": statistics.median(lens) if lens else 0,
        "over_15": sum(1 for n in lens if n > 15),
        "distinct": len({re.sub(r"\s+", "", q.lower()) for _, q in queries}),
    }


def parse_capture(path):
    rows = []
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if not line:
            continue
        try:
            rows.append(json.loads(line))
        except json.JSONDecodeError:
            continue
    recv = [r for r in rows if r.get("direction") == "recv"]
    types = Counter()
    agents = Counter()
    last_body = ""
    end = False
    for r in recv:
        body = r.get("body", "")
        last_body = body
        try:
            d = json.loads(body)
        except json.JSONDecodeError:
            d = {}
        types[d.get("type", "?")] += 1
        if d.get("agent"):
            agents[d["agent"]] += 1
        if "任务流程结束" in body:
            end = True
    return {
        "records": len(rows),
        "recv": len(recv),
        "types": dict(types),
        "agents": dict(agents),
        "end": end,
        "first_ts": rows[0]["ts"] if rows else "",
        "last_ts": rows[-1]["ts"] if rows else "",
        "conversation_id": next((r.get("conversationId") for r in rows if r.get("conversationId")), ""),
        "last_body_prefix": last_body[:200],
    }


def parse_langfuse(path):
    if not path:
        return None
    d = json.load(open(path, encoding="utf-8"))
    rows = d.get("data", d if isinstance(d, list) else [])
    gens = [r for r in rows if r.get("type") == "GENERATION"]
    by_model = defaultdict(lambda: {"calls": 0, "input": 0, "output": 0, "total": 0, "latency": 0.0})
    for r in gens:
        u = r.get("usageDetails") or {}
        b = by_model[r.get("name", "?")]
        b["calls"] += 1
        b["input"] += u.get("input", 0)
        b["output"] += u.get("output", 0)
        b["total"] += u.get("total", 0)
        b["latency"] += r.get("latency") or 0
    return {
        "generations": len(gens),
        "input": sum((r.get("usageDetails") or {}).get("input", 0) for r in gens),
        "output": sum((r.get("usageDetails") or {}).get("output", 0) for r in gens),
        "total": sum((r.get("usageDetails") or {}).get("total", 0) for r in gens),
        "zero_usage": sum(1 for r in gens if not (r.get("usageDetails") or {}).get("total")),
        "by_model": {k: {kk: round(vv, 1) if isinstance(vv, float) else vv for kk, vv in v.items()}
                     for k, v in by_model.items()},
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--log", required=True)
    ap.add_argument("--capture", required=True)
    ap.add_argument("--langfuse")
    ap.add_argument("--old")
    ap.add_argument("--out", default="")
    args = ap.parse_args()

    log = parse_log(read_log(args.log))
    cap = parse_capture(args.capture)
    lf = parse_langfuse(args.langfuse)
    old = json.load(open(args.old, encoding="utf-8")) if args.old else None
    qs = query_stats(log["web_queries"])

    lines = []
    lines.append("## 自动分析结果\n")
    lines.append("### 运行元数据\n")
    lines.append(f"- conversationId: `{cap['conversation_id']}`")
    lines.append(f"- 采集消息: {cap['recv']} 条，收到结束哨兵: {cap['end']}")
    lines.append(f"- 消息类型: {json.dumps(cap['types'], ensure_ascii=False)}")
    lines.append(f"- 消息来源 Agent: {json.dumps(cap['agents'], ensure_ascii=False)}")
    lines.append(f"- 首条/末条时间: {cap['first_ts']} / {cap['last_ts']}\n")

    lines.append("### LLM 调用与 token\n")
    lines.append("| 指标 | 旧 trace (2026-11-16) | 新基线 |")
    lines.append("|---|---:|---:|")
    if old:
        lines.append(f"| 调用次数 | {old['generations']} | {lf['generations'] if lf else '-'} |")
        lines.append(f"| input | {old['input']:,} | {lf['input']:,} |" if lf else "")
        lines.append(f"| output | {old['output']:,} | {lf['output']:,} |" if lf else "")
        lines.append(f"| total | {old['total']:,} | {lf['total']:,} |" if lf else "")
        lines.append(f"| 零 usage 调用 | {old['zero_usage_calls']} | {lf['zero_usage']} |" if lf else "")
    if lf:
        lines.append("\n按模型：\n")
        lines.append("| 模型 | 调用 | input | output | total | 延迟(s) |")
        lines.append("|---|---:|---:|---:|---:|---:|")
        for name, b in lf["by_model"].items():
            lines.append(f"| {name} | {b['calls']} | {b['input']:,} | {b['output']:,} | {b['total']:,} | {b['latency']:.1f} |")

    lines.append("\n### 网关调用\n")
    lines.append("| role | candidate | outcome | 次数 |")
    lines.append("|---|---|---|---:|")
    for (role, cand, outcome), n in sorted(log["gateway"].items()):
        lines.append(f"| {role} | {cand} | {outcome} | {n} |")
    lines.append("\n| role | candidate | 累计 latency(s) |")
    lines.append("|---|---|---:|")
    for (role, cand), ms in sorted(log["gateway_latency"].items()):
        lines.append(f"| {role} | {cand} | {ms / 1000:.1f} |")

    lines.append("\n### ReAct 步骤\n")
    lines.append(f"- step 日志条数: {len(log['steps'])}")
    lines.append(f"- 连续段（step=1 起算）: {len(log['segments'])}")
    lines.append(f"- 每段累计 token: {[c for _, c in log['segments']]}")
    lines.append(f"- finishReason: {dict(log['finish_reasons'])}")

    lines.append("\n### 查询统计（网络搜索）\n")
    lines.append(f"- query 总数: {qs['total']}，去重后: {qs['distinct']}")
    lines.append(f"- 重复 query（同线程 Jaccard≥0.8）: {qs['duplicates']}（{qs['duplicate_ratio']:.1%}）")
    lines.append(f"- 词数中位数: {qs['median_words']}，>15 词: {qs['over_15']}")
    lines.append(f"- KB 检索次数: {len(log['kb_queries'])}，命中: {sum(h for _, _, h in log['kb_hits'])}"
                 f"（{len(log['kb_hits'])} 次有命中记录）")
    if log["kb_hits"]:
        avg = statistics.mean(h for _, _, h in log["kb_hits"])
        lines.append(f"- KB 平均命中条数: {avg:.1f}")
    lines.append(f"- Tavily 返回条数统计: {len(log['search_found'])} 次")

    lines.append("\n### 错误/降级\n")
    for k, v in sorted(log["errors"].items()):
        lines.append(f"- {k}: {v}")

    lines.append("\n### 观察体积\n")
    if log["obs_sizes"]:
        lines.append(f"- obs 条数: {len(log['obs_sizes'])}，总字符: {sum(log['obs_sizes']):,}，"
                     f"中位数: {statistics.median(log['obs_sizes']):.0f}，最大: {max(log['obs_sizes']):,}")

    lines.append("\n### 逐线程查询明细\n")
    by_thread = defaultdict(list)
    for thread, q in log["web_queries"]:
        by_thread[thread].append(q)
    for thread, qs_ in by_thread.items():
        lines.append(f"- `{thread}`: {len(qs_)} 条")
        for q in qs_:
            lines.append(f"  - {q}")

    text = "\n".join(lines) + "\n"
    if args.out:
        open(args.out, "w", encoding="utf-8").write(text)
        print(f"wrote {args.out}")
    print(text)


if __name__ == "__main__":
    main()
