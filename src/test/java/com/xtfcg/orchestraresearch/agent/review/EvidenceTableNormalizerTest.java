package com.xtfcg.orchestraresearch.agent.review;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 弱模型 Writer 兜底：把违反契约的「强」行确定性降为「中」，
 * 并同步正文「强信源支持」表述；合法强行保持不变。
 */
class EvidenceTableNormalizerTest {

    private final EvidenceTableNormalizer normalizer = new EvidenceTableNormalizer();

    @Test
    void downgradesStrongSingleSourceRowAndBodyClaim() {
        var html = """
                <p>该数据来自独立机构，具备强信源支持。</p>
                <table>
                  <tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th><th>备注</th></tr>
                  <tr><td>85%</td><td>掘金</td><td>否</td><td>强</td><td>单一来源</td></tr>
                </table>
                """;

        var result = normalizer.normalize(html);

        assertThat(result).contains("<td>中</td>")
                .doesNotContain("<td>强</td>")
                .doesNotContain("强信源支持")
                .contains("证据等级见证据表");
        assertThat(new EvidenceTableValidator().validate(result, true)).isEmpty();
        assertThat(bodyClaimsStrongWithoutStrongRow(result)).isFalse();
    }

    @Test
    void downgradesPartialCrossCheck() {
        var html = """
                <table>
                  <tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>
                  <tr><td>岗位翻倍</td><td>智联招聘、北大国发院</td><td>是（部分）</td><td>强</td></tr>
                </table>
                """;

        var result = normalizer.normalize(html);

        assertThat(result).contains("中（单一来源").doesNotContain("<td>强</td>");
    }

    @Test
    void keepsLegitimateStrongRow() {
        var html = """
                <table>
                  <tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>
                  <tr><td>岗位翻倍</td><td>智联招聘、北大国发院</td><td>是</td><td>强</td></tr>
                </table>
                """;

        var result = normalizer.normalize(html);

        assertThat(result).contains("<td>强</td>");
    }

    @Test
    void leavesBodyClaimWhenThereIsNoEvidenceTable() {
        var html = "<p>该数据具备强信源支持。</p>";

        assertThat(normalizer.normalize(html)).isEqualTo(html);
    }

    private static boolean bodyClaimsStrongWithoutStrongRow(String html) {
        var validator = new EvidenceTableValidator();
        return validator.hasStrengthColumn(html)
                && (html.contains("强信源支持") || html.contains("具备强信源") || html.contains("强证据支持"))
                && !validator.hasStrongRow(html);
    }
}
