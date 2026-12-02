package com.xtfcg.orchestraresearch.agent.review;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ReportContract 是报告硬契约的唯一渲染源：必需章节、别名、证据分级、来源链接、优先级。
 * 修改 ReportProperties 后，渲染结果必须同步变化。
 */
class ReportContractTest {

    @Test
    void rendersRequiredSectionsAliasesAndRules() {
        var props = new ReportProperties();
        props.setRequiredSections(new ArrayList<>(List.of("研究背景", "自定义章节")));
        props.setSectionAliases(Map.of("自定义章节", List.of("自定义")));

        var text = new ReportContract(props).renderForPrompt();

        assertThat(text)
                .contains("研究背景、自定义章节")
                .contains("自定义章节 可用标题「自定义」替代")
                .contains("证据分级")
                .contains("来源链接")
                .contains("硬契约 > Reviewer 建议");
    }

    @Test
    void sectionPromptRendersEvidenceAndLinkRulesOnly() {
        var text = new ReportContract(new ReportProperties()).renderForSectionPrompt();

        assertThat(text)
                .contains("证据分级")
                .contains("来源链接")
                .doesNotContain("必需章节");
    }

    @Test
    void defaultFocusCoversKnownSectionsAndFallsBack() {
        assertThat(ReportContract.defaultFocus("研究背景")).contains("研究缘起");
        assertThat(ReportContract.defaultFocus("自定义章节")).contains("自定义章节");
    }

    @Test
    void configChangePropagatesToRenderedContract() {
        var props = new ReportProperties();
        var contract = new ReportContract(props);

        props.setRequiredSections(new ArrayList<>(List.of("新章节")));

        assertThat(contract.renderForPrompt()).contains("新章节");
    }
}
