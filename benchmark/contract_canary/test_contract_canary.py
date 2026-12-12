# -*- coding: utf-8 -*-
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import contract_rules
import run_contract_canary


class ContractRulesTest(unittest.TestCase):
    def test_strong_single_source_is_violation(self):
        html = (
            "<table><tr><th>数据项</th><th>原始来源</th>"
            "<th>是否交叉验证</th><th>证据强度</th></tr>"
            "<tr><td>85%</td><td>掘金</td><td>是</td><td>强</td></tr></table>"
        )
        self.assertTrue(contract_rules.strong_violations(html))

    def test_strong_partial_cross_check_is_violation(self):
        html = (
            "<table><tr><th>数据项</th><th>原始来源</th>"
            "<th>是否交叉验证</th><th>证据强度</th></tr>"
            "<tr><td>岗位翻倍</td><td>智联招聘、北大国发院</td>"
            "<td>是（部分）</td><td>强</td></tr></table>"
        )
        self.assertTrue(contract_rules.strong_violations(html))

    def test_strong_two_sources_and_cross_checked_passes(self):
        html = (
            "<table><tr><th>数据项</th><th>原始来源</th>"
            "<th>是否交叉验证</th><th>证据强度</th></tr>"
            "<tr><td>岗位翻倍</td><td>智联招聘、北大国发院</td>"
            "<td>是</td><td>强</td></tr></table>"
        )
        self.assertEqual([], contract_rules.strong_violations(html))

    def test_required_sections_accepts_conclusion_alias(self):
        html = (
            "<h1>报告</h1><h2>研究背景</h2><h2>结论</h2>"
            "<h2>关键发现</h2><h2>不足与风险</h2><h2>建议</h2>"
        )
        self.assertEqual([], contract_rules.required_section_status(
            html, ["研究背景", "核心结论", "关键发现", "不足与风险", "建议"]))

    def test_body_claim_without_strong_row(self):
        html = (
            "<p>该数据具备强信源支持。</p>"
            "<table><tr><th>数据项</th><th>原始来源</th>"
            "<th>证据强度</th></tr>"
            "<tr><td>85%</td><td>掘金</td><td>弱</td></tr></table>"
        )
        self.assertTrue(contract_rules.body_claims_strong_without_strong_row(html))

    def test_scorecard_requires_strength_column_when_task_asks(self):
        html = (
            "<h2>研究背景</h2><h2>核心结论</h2><h2>关键发现</h2>"
            "<h2>不足与风险</h2><h2>建议</h2>"
        )
        results = dict((name, (passed, detail))
                       for name, passed, detail in contract_rules.scorecard(
                           html, ["研究背景", "核心结论", "关键发现", "不足与风险", "建议"],
                           evidence_required=True))
        self.assertFalse(results["证据强度表"][0])

    def test_scorecard_reports_specific_failure(self):
        html = (
            "<h2>研究背景</h2><h2>核心结论</h2><h2>关键发现</h2>"
            "<h2>不足与风险</h2><h2>建议</h2>"
            "<p>报告声称已补全链接。</p>"
            "<table><tr><th>数据项</th><th>原始来源</th>"
            "<th>是否交叉验证</th><th>证据强度</th></tr>"
            "<tr><td>85%</td><td>掘金</td><td>否</td><td>强</td></tr></table>"
        )
        results = dict((name, (passed, detail))
                       for name, passed, detail in contract_rules.scorecard(
                           html, ["研究背景", "核心结论", "关键发现", "不足与风险", "建议"]))
        self.assertFalse(results["证据强度表"][0])
        self.assertFalse(results["来源链接"][0])


class CanaryFixtureTest(unittest.TestCase):
    def test_all_fixtures_render_without_placeholders(self):
        contract = run_contract_canary.load_contract()
        fixtures = run_contract_canary.load_fixtures()
        self.assertGreaterEqual(len(fixtures), 5)
        for path, fixture in fixtures:
            run_contract_canary.validate_fixture(path.name, fixture)
            system = run_contract_canary.render_system(fixture, contract)
            self.assertIn("报告硬契约", system, path.name)
            self.assertNotIn("{{", system, path.name)

    def test_check_assertions_detects_failure(self):
        fixture = {
            "name": "x",
            "assertions": {
                "table_has_column": "证据强度",
                "table_no_strong_single_source": True,
            },
        }
        bad = (
            "<table><tr><th>数据项</th><th>原始来源</th>"
            "<th>证据强度</th></tr>"
            "<tr><td>85%</td><td>掘金</td><td>强</td></tr></table>"
        )
        self.assertTrue(run_contract_canary.check_assertions(fixture, bad))


class AnalyzeScorecardTest(unittest.TestCase):
    def test_scorecard_section_reads_report(self):
        import tempfile

        sys.path.insert(0, str(HERE.parent))
        import analyze_langfuse_run

        file_id = "a" * 32
        html = (
            "<h2>研究背景</h2><h2>核心结论</h2><h2>关键发现</h2>"
            "<h2>不足与风险</h2><h2>建议</h2>"
            "<table><tr><th>数据项</th><th>原始来源</th>"
            "<th>是否交叉验证</th><th>证据强度</th></tr>"
            "<tr><td>85%</td><td>掘金</td><td>否</td><td>强</td></tr></table>"
        )
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / file_id).write_text(html, encoding="utf-8")
            generations = [{
                "type": "GENERATION",
                "name": "chat qwen4-max",
                "input": "你是一个任务规划AI。报告文件ID:" + file_id,
            }]
            lines = analyze_langfuse_run.contract_scorecard_section(
                generations, tmp,
                ["研究背景", "核心结论", "关键发现", "不足与风险", "建议"])

        text = "\n".join(lines)
        self.assertIn("契约记分卡", text)
        self.assertIn("证据强度表", text)
        self.assertIn("FAIL", text)

    def test_scorecard_section_flags_missing_column_when_task_requires_grading(self):
        import tempfile

        sys.path.insert(0, str(HERE.parent))
        import analyze_langfuse_run

        file_id = "b" * 32
        html = (
            "<h2>研究背景</h2><h2>核心结论</h2><h2>关键发现</h2>"
            "<h2>不足与风险</h2><h2>建议</h2>"
        )
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / file_id).write_text(html, encoding="utf-8")
            generations = [{
                "type": "GENERATION",
                "name": "chat qwen4-max",
                "input": "你是一个任务规划AI。任务要求保留证据强度列。报告文件ID:" + file_id,
            }]
            lines = analyze_langfuse_run.contract_scorecard_section(
                generations, tmp,
                ["研究背景", "核心结论", "关键发现", "不足与风险", "建议"])

        text = "\n".join(lines)
        self.assertIn("证据强度表", text)
        self.assertIn("FAIL", text)


if __name__ == "__main__":
    unittest.main()
