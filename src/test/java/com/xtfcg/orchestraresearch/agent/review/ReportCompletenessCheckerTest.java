package com.xtfcg.orchestraresearch.agent.review;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 报告完整性确定性检查：HTML 闭合、必需章节、最小长度；关闭时恒通过。
 */
class ReportCompletenessCheckerTest {

    private ReportProperties props;
    private ReportCompletenessChecker checker;

    @BeforeEach
    void setUp() {
        props = new ReportProperties();
        props.setMinChars(10);
        checker = new ReportCompletenessChecker(props);
    }

    private static String html(String body) {
        return "<html><body>" + body + "</body></html>";
    }

    private static String allSections() {
        return "<h1>研究背景</h1><h2>核心结论</h2><h2>关键发现</h2><h2>不足与风险</h2><h2>建议</h2>";
    }

    @Test
    void completeHtmlPasses() {
        var result = checker.check(html(allSections() + "<p>正文内容足够长。</p>"));

        assertThat(result.passed()).isTrue();
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void missingClosingHtmlFails() {
        var result = checker.check("<html><body>" + allSections() + "<p>结尾被截断");

        assertThat(result.passed()).isFalse();
        assertThat(result.problems()).anyMatch(p -> p.contains("未闭合"));
    }

    @Test
    void missingRequiredSectionFails() {
        var result = checker.check(html(
                "<h1>研究背景</h1><h2>核心结论</h2><h2>关键发现</h2><h2>不足与风险</h2>"));

        assertThat(result.passed()).isFalse();
        assertThat(result.problems()).anyMatch(p -> p.contains("建议"));
    }

    @Test
    void shortReportFails() {
        props.setMinChars(1000);
        var result = checker.check(html(allSections()));

        assertThat(result.passed()).isFalse();
        assertThat(result.problems()).anyMatch(p -> p.contains("长度不足"));
    }

    @Test
    void blankReportFails() {
        assertThat(checker.check(null).passed()).isFalse();
        assertThat(checker.check("   ").passed()).isFalse();
    }

    @Test
    void disabledSkipsAllChecks() {
        props.setEnabled(false);

        assertThat(checker.check("").passed()).isTrue();
    }

    @Test
    void conclusionAliasHeadingSatisfiesRequiredSection() {
        var result = checker.check(html(
                "<h1>研究背景</h1><h2>结论</h2><h2>关键发现</h2>"
                        + "<h2>不足与风险</h2><h2>建议</h2><p>正文内容足够长。</p>"));

        assertThat(result.passed()).isTrue();
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void conclusionAliasInBodyTextOnlyDoesNotCount() {
        var result = checker.check(html(
                "<h1>研究背景</h1><p>本文结论如下。</p><h2>关键发现</h2>"
                        + "<h2>不足与风险</h2><h2>建议</h2><p>正文内容足够长。</p>"));

        assertThat(result.passed()).isFalse();
        assertThat(result.problems()).anyMatch(p -> p.contains("核心结论"));
    }
}
