package com.xtfcg.orchestraresearch.agent.prompt;

import com.xtfcg.orchestraresearch.agent.review.ReportContract;
import com.xtfcg.orchestraresearch.agent.review.ReportProperties;
import com.xtfcg.orchestraresearch.constants.Constant;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 提示词契约注入：四份提示词只保留占位符，运行时由 ReportContract 渲染；
 * 不含占位符的提示词必须逐字不变。
 */
class PromptManagementContractTest {

    private static PromptManagement promptManagement(ReportContract contract) {
        var promptManagement = new PromptManagement();
        ReflectionTestUtils.setField(promptManagement, "locale", "/prompts");
        ReflectionTestUtils.setField(promptManagement, "reportContract", contract);
        return promptManagement;
    }

    private static String raw(String path) throws Exception {
        try (InputStream in = PromptManagementContractTest.class.getResourceAsStream(path)) {
            assertThat(in).as("classpath:" + path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void contractPlaceholdersRenderFromProperties() throws Exception {
        var props = new ReportProperties();
        props.setRequiredSections(new ArrayList<>(List.of("研究背景", "自定义章节")));
        var promptManagement = promptManagement(new ReportContract(props));
        promptManagement.init();

        for (String name : List.of(Constant.Prompts.REPORT_WRITER_OUTLINE_SYSTEM,
                Constant.Prompts.REPORT_WRITER_SYSTEM,
                Constant.Prompts.RESEARCH_PLANNER_SYSTEM,
                Constant.Prompts.QUALITY_REVIEWER)) {
            var prompt = promptManagement.getPrompt(name);
            assertThat(prompt).as(name).contains("自定义章节").doesNotContain("{{REPORT_CONTRACT}}");
        }

        var sectionPrompt = promptManagement.getPrompt(Constant.Prompts.REPORT_WRITER_SECTION_SYSTEM);
        assertThat(sectionPrompt)
                .contains("证据分级")
                .doesNotContain("{{REPORT_SECTION_CONTRACT}}");
    }

    @Test
    void promptsWithoutPlaceholderAreUnchanged() throws Exception {
        var props = new ReportProperties();
        props.setRequiredSections(new ArrayList<>(List.of("自定义章节")));
        var promptManagement = promptManagement(new ReportContract(props));
        promptManagement.init();

        var prompt = promptManagement.getPrompt(Constant.Prompts.DATA_ANALYST_SYSTEM);

        assertThat(prompt).doesNotContain("报告硬契约").doesNotContain("{{");
    }

    @Test
    void placeholderWithoutContractFailsFast() throws Exception {
        var promptManagement = new PromptManagement();
        ReflectionTestUtils.setField(promptManagement, "locale", "/prompts");
        promptManagement.init();

        assertThatThrownBy(() -> promptManagement.getPrompt(Constant.Prompts.RESEARCH_PLANNER_SYSTEM))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ReportContract");
    }

    @Test
    void rawPromptsDoNotHardcodeContractText() throws Exception {
        var outline = raw("/prompts/writer/ReportWriterOutlineSystem.txt");
        var section = raw("/prompts/writer/ReportWriterSectionSystem.txt");
        var writer = raw("/prompts/writer/ReportWriterSystem.txt");
        var planner = raw("/prompts/planner/ResearchPlannerSystem.txt");
        var reviewer = raw("/prompts/reviewer/QualityReviewerPrompt.txt");

        assertThat(outline).contains("{{REPORT_CONTRACT}}")
                .doesNotContain("研究背景、核心结论、关键发现、不足与风险、建议");
        assertThat(writer).contains("{{REPORT_CONTRACT}}")
                .doesNotContain("研究背景与目标、核心结论");
        assertThat(section).contains("{{REPORT_SECTION_CONTRACT}}")
                .doesNotContain("至少两个相互独立、非转载来源");
        assertThat(planner).contains("{{REPORT_CONTRACT}}")
                .doesNotContain("研究背景、核心结论、关键发现、不足与风险、建议");
        assertThat(reviewer).contains("{{REPORT_CONTRACT}}")
                .doesNotContain("研究背景、核心结论、关键发现、不足与风险、建议");
    }
}
