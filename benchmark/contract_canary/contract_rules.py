# -*- coding: utf-8 -*-
"""报告契约规则纯函数：canary 断言与 Langfuse 运行记分卡共用，不调用 LLM。

规则需与 Java 侧 ReportContract / EvidenceTableValidator 保持一致：
- 必需章节：研究背景、核心结论（可用标题「结论」替代）、关键发现、不足与风险、建议；
- 证据分级：至少两个相互独立、非转载来源才算「强」，单一/同源标「中/弱」并注明；
- 正文“强信源支持”不得与空强证据表并存；
- 声称已补全链接时必须有可点击 URL。
"""
import re

TABLE = re.compile(r"<table.*?</table>", re.S | re.I)
ROW = re.compile(r"<tr.*?</tr>", re.S | re.I)
CELL = re.compile(r"<t[dh][^>]*>(.*?)</t[dh]>", re.S | re.I)
HEADING = re.compile(r"<h[1-6][^>]*>(.*?)</h[1-6]>", re.S | re.I)
TAG = re.compile(r"<[^>]+>")
SOURCE_SPLIT = re.compile(r"[、,，/;；\s]+")
YEAR = re.compile(r"^\d{4}.*$")
NUMBER = re.compile(r"^\d+$")

SECTION_ALIASES = {"核心结论": ["结论"]}


def clean(text):
    return re.sub(r"\s+", " ", TAG.sub(" ", text or "")).strip()


def visible_text(html):
    return re.sub(r"\s+", " ", TAG.sub(" ", html or ""))


def headings(html):
    return [clean(m.group(1)) for m in HEADING.finditer(html or "")]


def tables(html):
    result = []
    for table in TABLE.findall(html or ""):
        rows = []
        for row in ROW.findall(table):
            cells = [clean(c) for c in CELL.findall(row)]
            if cells:
                rows.append(cells)
        if rows:
            result.append(rows)
    return result


def header_index(header, keyword):
    for i, cell in enumerate(header):
        if keyword in cell:
            return i
    return -1


def has_table_column(html, column):
    return any(header_index(rows[0], column) >= 0 for rows in tables(html))


def has_strength_column(html):
    return has_table_column(html, "证据强度")


def rows_with_strength(html):
    result = []
    for rows in tables(html):
        si = header_index(rows[0], "证据强度")
        if si < 0:
            continue
        result.extend(row for row in rows[1:] if si < len(row))
    return result


def has_strong_row(html):
    for rows in tables(html):
        si = header_index(rows[0], "证据强度")
        if si < 0:
            continue
        for row in rows[1:]:
            if si < len(row) and "强" in row[si]:
                return True
    return False


def source_tokens(raw):
    result = set()
    for token in SOURCE_SPLIT.split(raw or ""):
        token = token.strip()
        if not token or NUMBER.match(token) or YEAR.match(token):
            continue
        result.add(token.lower())
    return result


def strong_violations(html):
    """返回证据强度表中「强」行的违规说明；空列表表示通过。"""
    problems = []
    for rows in tables(html):
        header = rows[0]
        si = header_index(header, "证据强度")
        if si < 0:
            continue
        soi = header_index(header, "来源")
        ci = header_index(header, "交叉")
        if ci < 0:
            ci = header_index(header, "核验")
        for idx, row in enumerate(rows[1:], start=2):
            if si >= len(row) or "强" not in row[si]:
                continue
            if ci >= 0 and ci < len(row):
                cross = row[ci]
                if any(k in cross for k in ("否", "部分", "间接")):
                    problems.append(f"第 {idx} 行标强但交叉验证为「{cross}」")
            if soi >= 0 and soi < len(row):
                if len(source_tokens(row[soi])) < 2:
                    problems.append(f"第 {idx} 行标强但来源不足两个独立信源")
            if any(k in cell for cell in row for k in ("单一来源", "同源转载", "未交叉核验")):
                problems.append(f"第 {idx} 行标强但行内自述单一/同源来源")
    return problems


def body_claims_strong_without_strong_row(html):
    text = html or ""
    claims = any(k in text for k in ("强信源支持", "具备强信源", "强证据支持"))
    return claims and has_strength_column(text) and not has_strong_row(text)


def claims_complete_links_without_url(html):
    text = html or ""
    return ("已补全" in text and "链接" in text
            and "http://" not in text and "https://" not in text)


def table_header_issues(html):
    issues = []
    for idx, table in enumerate(TABLE.findall(html or ""), start=1):
        first_row = ROW.search(table)
        if first_row and "<th" not in first_row.group(0).lower():
            issues.append(f"第 {idx} 个表格缺少表头")
    return issues


def required_section_status(html, required):
    text = visible_text(html)
    heads = headings(html)
    missing = []
    for name in required:
        if name in text:
            continue
        if any(alias in heading for alias in SECTION_ALIASES.get(name, [])
               for heading in heads):
            continue
        missing.append(name)
    return missing


def scorecard(html, required, evidence_required=False):
    """返回 [(规则, passed, 详情)]，供 analyze_langfuse_run.py 输出。

    evidence_required 由调用方从 Planner 上下文判断（任务是否要求证据分级）。
    """
    results = []
    missing = required_section_status(html, required)
    results.append(("必需章节", not missing,
                    "缺少：" + "、".join(missing) if missing else "齐全"))

    if evidence_required and not has_strength_column(html):
        results.append(("证据强度表", False,
                        "任务要求证据分级，但报告缺少独立「证据强度」列"))
    elif has_strength_column(html):
        violations = strong_violations(html)
        results.append(("证据强度表", not violations,
                        "；".join(violations) if violations else "通过"))
    else:
        results.append(("证据强度表", True, "未包含证据强度表（N/A）"))

    body_claim = body_claims_strong_without_strong_row(html)
    results.append(("正文强信源一致性", not body_claim,
                    "正文宣称强信源但证据表无强项" if body_claim else "通过"))

    link_claim = claims_complete_links_without_url(html)
    results.append(("来源链接", not link_claim,
                    "声称已补全链接但没有可点击 URL" if link_claim else "通过"))

    header_issues = table_header_issues(html)
    results.append(("表格表头", not header_issues,
                    "；".join(header_issues) if header_issues else "通过"))
    return results
