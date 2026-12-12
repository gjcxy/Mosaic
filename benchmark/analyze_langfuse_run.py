#!/usr/bin/env python3
"""按任务时间窗拉取 Langfuse observations，输出截断/检索词/审核闭环分析。

用法:
  # 环境变量 LANGFUSE_HOST / LANGFUSE_PUBLIC_KEY / LANGFUSE_KEY 已配置
  python benchmark/analyze_langfuse_run.py --from 2026-11-25T08:35:00Z --to 2026-11-25T09:05:00Z \
      --report-dir D:/tmp/my-manus --out benchmark/trace_analysis.md

  # 按会话定位时间窗
  python benchmark/analyze_langfuse_run.py --session tab-jz0xzhqa --report-dir D:/tmp/my-manus

只用标准库；Langfuse 旧 /api/public/traces 已下线，这里走 v2 observations。
"""
import argparse
import base64
import collections
import datetime as dt
import json
import os
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "contract_canary"))
import contract_rules  # noqa: E402

FIELDS = "core,basic,usage,io,metadata"
DEFAULT_REQUIRED = ["研究背景", "核心结论", "关键发现", "不足与风险", "建议"]
SECTION_ALIASES = {"核心结论": ["结论"]}


def api_get(path, params):
    host = os.environ.get("LANGFUSE_HOST", "https://us.cloud.langfuse.com").rstrip("/")
    pk = os.environ["LANGFUSE_PUBLIC_KEY"]
    sk = os.environ["LANGFUSE_KEY"]
    auth = base64.b64encode(f"{pk}:{sk}".encode()).decode()
    url = host + path + "?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, headers={"Authorization": f"Basic {auth}"})
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_observations(start, end, session=None):
    rows, page = [], 1
    while True:
        data = api_get("/api/public/v2/observations", {
            "fields": FIELDS,
            "fromStartTime": start,
            "toStartTime": end,
            "limit": 200,
            "page": page,
        })
        batch = data.get("data") or []
        rows.extend(batch)
        if len(batch) < 200:
            break
        page += 1
    rows.sort(key=lambda r: r.get("startTime") or "")
    if session:
        roots = [r for r in rows if r.get("sessionId") == session]
        if roots:
            lo = min(r.get("startTime") for r in roots)
            hi = max((r.get("endTime") or r.get("startTime")) for r in roots)
            rows = [r for r in rows if (r.get("startTime") or "") <= hi
                    and (r.get("endTime") or r.get("startTime") or "") >= lo]
        else:
            rows = [r for r in rows if r.get("sessionId") == session]
    return rows


def text(value):
    if isinstance(value, (dict, list)):
        return json.dumps(value, ensure_ascii=False)
    return value or ""


def meta(r):
    return r.get("metadata") or {}


def finish_reasons(r):
    value = meta(r).get("attributes.gen_ai.response.finish_reasons") or []
    return ",".join(value) if isinstance(value, list) else str(value)


def max_tokens(r):
    return meta(r).get("attributes.gen_ai.request.max_tokens")


def model(r):
    return meta(r).get("attributes.gen_ai.request.model")


def agent_name(r):
    prompt = text(r.get("input"))
    if "任务规划AI" in prompt:
        return "Planner"
    if "研究数据采集助手" in prompt:
        return "Researcher"
    if "资深数据分析师" in prompt:
        return "Analyst"
    if "研究报告结构规划助手" in prompt:
        return "Writer-Outline"
    if "报告撰写助手" in prompt:
        return "Writer-Section"
    if "质量评估专家" in prompt:
        return "Reviewer-Eval"
    if "质量审核专家" in prompt:
        return "Reviewer-Judge"
    return "Other"


def researcher_subtask(r):
    m = re.search(r"# 子任务\s*\n(.*?)\n\s*现在，以最终任务", text(r.get("input")), re.S)
    return " ".join(m.group(1).split()) if m else ""


def esc(value):
    return str(value or "").replace("|", "\\|")


def truncation_section(generations):
    lines = ["## 1. 生成调用与截断检查", "",
             "| # | 时间 | Agent | 模型 | finish | max_tokens | input | output | 耗时s | 输出字符 | 输出结尾 |",
             "|---:|---|---|---|---:|---:|---:|---:|---:|---:|---|"]
    flagged = []
    for i, r in enumerate(generations):
        out = text(r.get("output"))
        limit = max_tokens(r)
        is_truncated = "LENGTH" in finish_reasons(r).upper() or (
            limit and (r.get("outputUsage") or 0) >= int(limit)
        )
        if is_truncated:
            flagged.append(i)
        lines.append(
            f"| {i} | {(r.get('startTime') or '')[11:19]} | {agent_name(r)} | {model(r)} "
            f"| {finish_reasons(r)} | {limit} | {r.get('inputUsage')} | {r.get('outputUsage')} "
            f"| {float(r.get('latency') or 0):.1f} | {len(out)} | {esc(out.strip()[-60:])} |"
        )
    lines += ["", f"**命中截断信号（finish=LENGTH 或 output>=max_tokens）的调用：{flagged or '无'}**", ""]
    return lines


def usage_section(generations):
    lines = ["## 2. 用量汇总", "", "| 模型 | 调用数 | input tokens | output tokens |", "|---|---:|---:|---:|"]
    by_model = collections.defaultdict(lambda: [0, 0, 0])
    for r in generations:
        item = by_model[model(r)]
        item[0] += 1
        item[1] += r.get("inputUsage") or 0
        item[2] += r.get("outputUsage") or 0
    for name, (count, inp, out) in by_model.items():
        lines.append(f"| {name} | {count} | {inp} | {out} |")
    zero = sum(1 for r in generations if not (r.get("inputUsage") or r.get("outputUsage")))
    lines += ["", f"> {zero} 条调用 usage 为 0（多为工具调用响应未回传 usage），总量偏低。", "",
              "| Agent | 调用数 | input | output |", "|---|---:|---:|---:|"]
    by_agent = collections.defaultdict(lambda: [0, 0, 0])
    for r in generations:
        item = by_agent[agent_name(r)]
        item[0] += 1
        item[1] += r.get("inputUsage") or 0
        item[2] += r.get("outputUsage") or 0
    for name, (count, inp, out) in sorted(by_agent.items(), key=lambda kv: -kv[1][2]):
        lines.append(f"| {name} | {count} | {inp} | {out} |")
    lines.append("")
    return lines


def query_section(generations):
    lines = ["## 3. 检索词与子任务", ""]
    subtasks = collections.OrderedDict()
    for r in generations:
        if agent_name(r) == "Researcher":
            st = researcher_subtask(r)
            if st and st not in subtasks:
                subtasks[st] = chr(65 + len(subtasks))
    data = collections.defaultdict(dict)
    multi_key = collections.Counter()
    for r in generations:
        if agent_name(r) != "Researcher":
            continue
        st = researcher_subtask(r)
        if not st:
            continue
        prompt = text(r.get("input"))
        # 形如 {searchWeb={...}, searchKnowledgeBase={...}}->"..." 的多 key action：
        # ReActBaseAgent 只执行 map 的第一个 key，第二个工具会被静默丢弃
        for _ in re.finditer(r"searchWeb=\{[^{}]*\},\s*searchKnowledgeBase=", prompt):
            multi_key[st] += 1
        for _ in re.finditer(r"searchKnowledgeBase=\{[^{}]*\},\s*searchWeb=", prompt):
            multi_key[st] += 1
        for m in re.finditer(r'(?:searchWeb=|"searchWeb":)\s*\{\s*"query"\s*:\s*"([^"]+)"', prompt):
            q = m.group(1)
            if q in data[st]:
                continue
            pos = prompt.find('->"', m.end())
            obs = prompt[pos + 3:pos + 900] if pos >= 0 else ""
            count = re.search(r"共找到(\d+)条结果", obs)
            data[st][q] = {
                "tool": "searchWeb",
                "count": int(count.group(1)) if count else None,
                "split": "已自动拆分为短 query" in obs,
                "empty": "未搜索到" in obs or "无响应" in obs,
                "corrupt": "[历史观察已压缩" in q or "\n" in q,
            }
        for m in re.finditer(
                r'(?:searchKnowledgeBase=|"searchKnowledgeBase":)\s*\{\s*"query"\s*:\s*"([^"]+)"'
                r'(?:[^}]*?"topK"\s*:\s*(\d+))?', prompt):
            q = m.group(1)
            if q in data[st]:
                continue
            pos = prompt.find('->"', m.end())
            obs = prompt[pos + 3:pos + 500] if pos >= 0 else ""
            count = re.search(r"命中(\d+)条结果", obs)
            data[st][q] = {
                "tool": "searchKnowledgeBase",
                "topK": m.group(2),
                "count": int(count.group(1)) if count else None,
                "executed": "知识库检索[" in obs or "知识库中未检索到" in obs,
            }
    for st, label in subtasks.items():
        items = data[st]
        web = [x for x in items.values() if x["tool"] == "searchWeb"]
        kb = [x for x in items.values() if x["tool"] == "searchKnowledgeBase"]
        missing_kb = sum(1 for x in kb if not x.get("executed"))
        lines += [f"### 子任务 {label}：{st}", "",
                  f"- 唯一 searchWeb query: {len(web)}；searchKnowledgeBase query: {len(kb)}；"
                  f"拆分告警: {sum(1 for x in web if x.get('split'))}；空结果: {sum(1 for x in web if x.get('empty'))}；"
                  f"压缩残片: {sum(1 for x in web if x.get('corrupt'))}；"
                  f"KB 未回传结果: {missing_kb}",
                  f"- 检测到 searchWeb+searchKnowledgeBase 同 map 的多 key action: {multi_key[st]} 次（含历史重复，实际被丢弃的 KB 调用见上行）", "",
                  "| # | 工具 | query | topK | 结果数 | 拆分 | KB已执行 |", "|---:|---|---|---:|---:|---|---|"]
        for i, (q, x) in enumerate(list(items.items()), 1):
            kb_flag = "" if x["tool"] == "searchWeb" else ("Y" if x.get("executed") else "N")
            lines.append(f"| {i} | {x['tool']} | {esc(q)} | {x.get('topK') or ''} | "
                         f"{x['count'] if x['count'] is not None else ''} | "
                         f"{'Y' if x.get('split') else ''} | {kb_flag} |")
        lines.append("")
    return lines


def review_section(generations):
    planners = [g for g in generations if agent_name(g) == "Planner"]
    if not planners:
        return ["## 4. 审核闭环", "", "未找到 Planner 调用。", ""]
    prompt = text(planners[-1].get("input"))
    lines = ["## 4. 审核闭环", ""]
    for m in re.finditer(r"\[reviewerAgent,Task:(.*?),Result:(.*?),resultStep", prompt, re.S):
        lines.append(f"- 送审: {m.group(1)[:70].strip()}…")
        lines.append(f"  - 结果: {m.group(2)[:240].strip().replace(chr(10), ' ')}")
    lines.append("")
    return lines


def report_file_id(generations):
    planners = [g for g in generations if agent_name(g) == "Planner"]
    if not planners:
        return None
    prompt = text(planners[-1].get("input"))
    ids = re.findall(r"报告文件ID[:：]\s*([0-9a-f]{32})", prompt)
    return ids[-1] if ids else None


def report_section(generations, report_dir, required):
    if not report_dir:
        return []
    planners = [g for g in generations if agent_name(g) == "Planner"]
    if not planners:
        return []
    file_id = report_file_id(generations)
    if not file_id:
        return ["## 5. 最终报告章节检查", "", "未在 Planner 上下文中找到报告文件 ID。", ""]
    path = Path(report_dir) / file_id
    lines = ["## 5. 最终报告章节检查", "", f"- 文件: `{path}`"]
    if not path.exists():
        lines += ["- 文件不存在（检查 --report-dir 或运行环境是否为同一台机器）。", ""]
        return lines
    html = path.read_text(encoding="utf-8", errors="replace")
    headings = []
    for m in re.finditer(r"<h([1-6])[^>]*>(.*?)</h\1>", html, re.S):
        headings.append(re.sub(r"<[^>]+>", "", m.group(2)).strip())
    lines.append(f"- 大小: {len(html)} 字符；标题数: {len(headings)}")
    for name in required:
        exact = any(name in h for h in headings)
        alias_hit = next((alias for alias in SECTION_ALIASES.get(name, [])
                          if any(alias in h for h in headings)), None)
        hit = exact or alias_hit is not None
        suffix = f"（别名「{alias_hit}」）" if hit and not exact else ""
        lines.append(f"- 必需章节「{name}」: {'OK' if hit else '缺失'}{suffix}")
    lines.append(f"- HTML 闭合: {'OK' if html.rstrip().endswith('</html>') else '未闭合'}")
    lines.append("")
    return lines


def evidence_grading_required(generations):
    """从最后一次 Planner 上下文判断任务是否要求证据分级。"""
    planners = [g for g in generations if agent_name(g) == "Planner"]
    if not planners:
        return False
    prompt = text(planners[-1].get("input"))
    return any(keyword in prompt
               for keyword in ("证据强度", "证据分级", "REVISION_ITEMS", "不得回退"))


def contract_scorecard_section(generations, report_dir, required):
    """契约记分卡：必需章节、证据分级、正文强信源一致性、来源链接、表格表头。"""
    lines = ["## 6. 契约记分卡", ""]
    if not report_dir:
        lines += ["未配置 --report-dir，跳过。", ""]
        return lines
    file_id = report_file_id(generations)
    if not file_id:
        lines += ["未在 Planner 上下文中找到报告文件 ID。", ""]
        return lines
    path = Path(report_dir) / file_id
    if not path.exists():
        lines += [f"- 文件不存在：`{path}`", ""]
        return lines
    html = path.read_text(encoding="utf-8", errors="replace")
    lines += ["| 规则 | 结果 | 详情 |", "|---|---|---|"]
    evidence_required = evidence_grading_required(generations)
    for name, passed, detail in contract_rules.scorecard(html, required, evidence_required):
        lines.append(f"| {name} | {'PASS' if passed else 'FAIL'} | {esc(detail)} |")
    lines.append("")
    return lines


def main():
    parser = argparse.ArgumentParser(description="Langfuse 任务分析：截断 / 检索词 / 审核闭环")
    parser.add_argument("--from", dest="start", help="ISO8601 起始（UTC），默认最近 24 小时")
    parser.add_argument("--to", dest="end", help="ISO8601 结束（UTC），默认现在")
    parser.add_argument("--session", help="按 sessionId 定位根 observation 的时间窗")
    parser.add_argument("--report-dir", help="报告文件目录（如 D:/tmp/my-manus）")
    parser.add_argument("--required-sections", nargs="*", default=DEFAULT_REQUIRED)
    parser.add_argument("--out", help="Markdown 输出路径；省略则打印到 stdout")
    args = parser.parse_args()

    now = dt.datetime.now(dt.timezone.utc)
    end = args.end or now.strftime("%Y-%m-%dT%H:%M:%SZ")
    start = args.start or (now - dt.timedelta(hours=24)).strftime("%Y-%m-%dT%H:%M:%SZ")

    rows = fetch_observations(start, end, args.session)
    generations = [r for r in rows if r.get("type") == "GENERATION"]
    if not gens_ok(generations):
        print(f"时间窗 {start} ~ {end} 内没有 GENERATION；请检查 --from/--to 或 --session。", file=sys.stderr)
        return 1

    lines = ["# Langfuse 任务分析", "",
             f"- 时间窗: {start} → {end}",
             f"- Observations: {len(rows)}（GENERATION {len(generations)}）", ""]
    lines += truncation_section(generations)
    lines += usage_section(generations)
    lines += query_section(generations)
    lines += review_section(generations)
    lines += report_section(generations, args.report_dir, args.required_sections)
    lines += contract_scorecard_section(generations, args.report_dir, args.required_sections)

    output = "\n".join(lines)
    if args.out:
        Path(args.out).write_text(output, encoding="utf-8")
        print(f"written {args.out} ({len(output)} chars)")
    else:
        print(output)
    return 0


def gens_ok(generations):
    return bool(generations)


if __name__ == "__main__":
    sys.exit(main())
