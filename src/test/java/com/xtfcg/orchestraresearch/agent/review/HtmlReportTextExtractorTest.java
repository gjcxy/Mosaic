package com.xtfcg.orchestraresearch.agent.review;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 审核输入提取：去 CSS/JS，保留标题层级、列表与表格结构。
 */
class HtmlReportTextExtractorTest {

    @Test
    void removesStyleAndScriptButKeepsHeadingsAndText() {
        var html = """
                <html><head>
                <style>:root { --bg: #f4f7fb; color: red; }</style>
                <script>alert('noise')</script>
                </head><body>
                <h1>研究报告</h1><p>正文内容</p>
                </body></html>
                """;

        var text = HtmlReportTextExtractor.extract(html);

        assertThat(text).doesNotContain("--bg", "color: red", "alert('noise')");
        assertThat(text).contains("# 研究报告", "正文内容");
    }

    @Test
    void preservesListAndTableStructure() {
        var html = """
                <h2>关键发现</h2>
                <ul><li>要点一</li><li>要点二</li></ul>
                <table><tr><td>姓名</td><td>年龄</td></tr></table>
                """;

        var text = HtmlReportTextExtractor.extract(html);

        assertThat(text).contains("## 关键发现", "- 要点一", "- 要点二", "| 姓名 | 年龄 |");
    }

    @Test
    void stripsRemainingTagsAndUnescapesEntities() {
        var text = HtmlReportTextExtractor.extract("<div>价格 &lt; 100 &amp; 库存 &gt; 0</div>");

        assertThat(text).isEqualTo("价格 < 100 & 库存 > 0");
    }

    @Test
    void blankInputReturnsEmpty() {
        assertThat(HtmlReportTextExtractor.extract(null)).isEmpty();
        assertThat(HtmlReportTextExtractor.extract("   ")).isEmpty();
    }
}
