package com.xtfcg.orchestraresearch.agent.review;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 证据强度表确定性校验：
 * 要求分级时必须有独立列；「强」行不得是单一/同源来源或“否/部分/间接”交叉验证。
 */
class EvidenceTableValidatorTest {

    private final EvidenceTableValidator validator = new EvidenceTableValidator();

    @Test
    void requiresStrengthColumnWhenTaskAsksForGrading() {
        var problems = validator.validate("<table><tr><th>数据项</th><th>来源</th></tr>"
                + "<tr><td>85%</td><td>掘金</td></tr></table>", true);

        assertThat(problems).anyMatch(p -> p.contains("证据强度"));
    }

    @Test
    void rejectsStrongRowWithPartlyCrossCheckedSource() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>"
                + "<tr><td>岗位翻倍</td><td>智联招聘</td><td>是（部分）</td><td>强</td></tr></table>";

        assertThat(validator.validate(html, true)).anyMatch(p -> p.contains("交叉验证"));
    }

    @Test
    void rejectsStrongRowWithSingleSource() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>"
                + "<tr><td>28%</td><td>掘金网，2025</td><td>是</td><td>强</td></tr></table>";

        assertThat(validator.validate(html, true)).anyMatch(p -> p.contains("来源不足"));
    }

    @Test
    void acceptsStrongRowWithTwoSourcesAndIndependentCrossCheck() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>是否交叉验证</th><th>证据强度</th></tr>"
                + "<tr><td>岗位翻倍</td><td>智联招聘、北大国发院</td><td>是</td><td>强</td></tr></table>";

        assertThat(validator.validate(html, true)).isEmpty();
    }

    @Test
    void detectsWhetherAnyStrongRowExists() {
        var weak = "<table><tr><th>数据项</th><th>原始来源</th><th>证据强度</th></tr>"
                + "<tr><td>a</td><td>掘金</td><td>弱</td></tr></table>";
        var strong = weak.replace("<td>弱</td>", "<td>强</td>");

        assertThat(validator.hasStrongRow(weak)).isFalse();
        assertThat(validator.hasStrongRow(strong)).isTrue();
    }

    @Test
    void detectsContradictingRemarkOnStrongRow() {
        var html = "<table><tr><th>数据项</th><th>原始来源</th><th>证据强度</th><th>备注</th></tr>"
                + "<tr><td>85%</td><td>掘金、CSDN、36氪</td><td>强</td><td>单一来源，未经交叉核验</td></tr></table>";

        assertThat(validator.validate(html, true)).anyMatch(p -> p.contains("单一来源"));
    }
}
