#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""报告契约 canary：默认 dry-run，只校验 fixtures/提示词；加 --live 才会调用模型。

用法:
  # 安全默认：不调用 LLM，只校验 fixture 与提示词占位符
  python benchmark/contract_canary/run_contract_canary.py

  # 列出用例
  python benchmark/contract_canary/run_contract_canary.py --list

  # 真正调用模型（会消耗额度，执行前请确认）
  python benchmark/contract_canary/run_contract_canary.py --live --fixture evidence-single-source
"""
import argparse
import json
import os
import re
import sys
import time
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO_ROOT = HERE.parents[1]
FIXTURE_DIR = HERE / "fixtures"
API_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"

sys.path.insert(0, str(HERE))
import contract_rules  # noqa: E402

KNOWN_ASSERTIONS = {
    "contains", "not_contains", "regex", "table_has_column",
    "table_no_strong_single_source", "body_claim_consistency",
    "has_http", "table_headers",
}


def load_contract():
    return json.loads((FIXTURE_DIR / "_contract.json").read_text(encoding="utf-8"))


def load_fixtures():
    fixtures = []
    for path in sorted(FIXTURE_DIR.glob("*.json")):
        if path.name.startswith("_"):
            continue
        fixtures.append((path, json.loads(path.read_text(encoding="utf-8"))))
    return fixtures


def render_system(fixture, contract):
    if "system_file" not in fixture:
        return fixture.get("system", "")
    path = REPO_ROOT / fixture["system_file"]
    if not path.exists():
        raise ValueError(f"system_file 不存在: {fixture['system_file']}")
    text = path.read_text(encoding="utf-8")
    text = text.replace("{{REPORT_CONTRACT}}", contract["full"])
    text = text.replace("{{REPORT_SECTION_CONTRACT}}", contract["section"])
    if "{{" in text:
        match = re.search(r"\{\{[^}]+\}\}", text)
        raise ValueError(f"{fixture.get('name')} 存在未渲染占位符: {match.group(0) if match else '{{'}")
    return text


def validate_fixture(name, fixture):
    if not fixture.get("name"):
        raise ValueError("fixture 缺少 name")
    if not fixture.get("user"):
        raise ValueError(f"{name} 缺少 user")
    unknown = set(fixture.get("assertions", {})) - KNOWN_ASSERTIONS
    if unknown:
        raise ValueError(f"{name} 存在未知断言: {sorted(unknown)}")
    if not fixture.get("assertions"):
        raise ValueError(f"{name} 缺少 assertions")


def check_assertions(fixture, output):
    failures = []
    assertions = fixture.get("assertions", {})
    for text in assertions.get("contains", []):
        if text not in output:
            failures.append(f"缺少: {text}")
    for text in assertions.get("not_contains", []):
        if text in output:
            failures.append(f"不应包含: {text}")
    for pattern in assertions.get("regex", []):
        if not re.search(pattern, output, re.S):
            failures.append(f"正则未命中: {pattern}")
    column = assertions.get("table_has_column")
    if column and not contract_rules.has_table_column(output, column):
        failures.append(f"表格缺少列: {column}")
    if assertions.get("table_no_strong_single_source"):
        violations = contract_rules.strong_violations(output)
        failures.extend(f"证据强度违规: {v}" for v in violations)
    if assertions.get("body_claim_consistency") and \
            contract_rules.body_claims_strong_without_strong_row(output):
        failures.append("正文宣称强信源但证据表无强项")
    if assertions.get("has_http") and "http://" not in output and "https://" not in output:
        failures.append("缺少可点击 URL")
    if assertions.get("table_headers"):
        failures.extend(f"表格渲染: {v}" for v in contract_rules.table_header_issues(output))
    return failures


def call_model(fixture, model_override=None):
    api_key = os.environ.get("DASH_SCOPE_API_KEY")
    if not api_key:
        raise RuntimeError("缺少 DASH_SCOPE_API_KEY")
    body = {
        "model": model_override or fixture.get("model", "qwen4-max"),
        "messages": [
            {"role": "system", "content": fixture["_system"]},
            {"role": "user", "content": fixture["user"]},
        ],
        "max_tokens": fixture.get("max_tokens", 4096),
        "stream": False,
    }
    request = urllib.request.Request(
        API_URL,
        data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
        headers={"Authorization": f"Bearer {api_key}",
                 "Content-Type": "application/json; charset=utf-8"},
        method="POST",
    )
    started = time.time()
    with urllib.request.urlopen(request, timeout=300) as response:
        payload = json.loads(response.read().decode("utf-8"))
    elapsed = time.time() - started
    choice = (payload.get("choices") or [{}])[0]
    return (choice.get("message") or {}).get("content") or "", elapsed


def main():
    parser = argparse.ArgumentParser(description="报告契约 canary（默认 dry-run）")
    parser.add_argument("--live", action="store_true", help="真正调用模型；不加则只做 dry-run")
    parser.add_argument("--fixture", help="只跑指定 fixture")
    parser.add_argument("--list", action="store_true", help="列出用例")
    parser.add_argument("--model", help="覆盖 fixture 中的 model")
    parser.add_argument("--out", help="保存模型原始输出目录")
    args = parser.parse_args()

    contract = load_contract()
    fixtures = load_fixtures()
    if args.fixture:
        fixtures = [(p, f) for p, f in fixtures if f.get("name") == args.fixture]
        if not fixtures:
            print(f"未找到 fixture: {args.fixture}", file=sys.stderr)
            return 2

    if args.list:
        for path, fixture in fixtures:
            print(f"{fixture.get('name')}: {path.name} assertions={sorted(fixture.get('assertions', {}))}")
        return 0

    # dry-run：加载并渲染系统提示词，不调用模型
    for path, fixture in fixtures:
        validate_fixture(path.name, fixture)
        fixture["_system"] = render_system(fixture, contract)
    print(f"DRY-RUN OK: {len(fixtures)} fixtures，提示词占位符已渲染，未调用模型")

    if not args.live:
        print("未加 --live，仅 dry-run。真实调用会消耗模型额度，请确认后再执行。")
        return 0

    out_dir = Path(args.out) if args.out else None
    if out_dir:
        out_dir.mkdir(parents=True, exist_ok=True)

    failures = 0
    for path, fixture in fixtures:
        name = fixture["name"]
        try:
            output, elapsed = call_model(fixture, args.model)
        except Exception as error:  # noqa: BLE001
            print(f"[FAIL] {name}: 调用失败 {error!r}")
            failures += 1
            continue
        problems = check_assertions(fixture, output)
        if problems:
            failures += 1
            print(f"[FAIL] {name} ({elapsed:.1f}s)")
            for problem in problems:
                print(f"  - {problem}")
        else:
            print(f"[PASS] {name} ({elapsed:.1f}s)")
        if out_dir:
            (out_dir / f"{name}.txt").write_text(output, encoding="utf-8")

    print(f"RESULT: {len(fixtures) - failures}/{len(fixtures)} PASS")
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
