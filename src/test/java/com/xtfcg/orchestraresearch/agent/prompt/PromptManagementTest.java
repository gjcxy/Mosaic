package com.xtfcg.orchestraresearch.agent.prompt;

import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.review.ReportContract;
import com.xtfcg.orchestraresearch.agent.review.ReportProperties;
import com.xtfcg.orchestraresearch.constants.Constant;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PromptManagement 测试：
 * 1. 启动期校验：Constant.Prompts 声明的每个提示词都必须有对应文件——
 *    名字写错或文件漏打包时直接启动失败，而不是运行期静默拿到空提示词
 * 2. getPrompt 取不到时抛异常（旧实现返回 null，一路走到空 system prompt 且无任何报错）
 */
class PromptManagementTest {

    /** 脱离 Spring 构造实例：locale 为 @Value 注入字段，需手动补（与 yaml 默认值一致） */
    private PromptManagement newPromptManagement() {
        var promptManagement = new PromptManagement();
        ReflectionTestUtils.setField(promptManagement, "locale", "/prompts");
        ReflectionTestUtils.setField(promptManagement, "reportContract",
                new ReportContract(new ReportProperties()));
        return promptManagement;
    }

    @Test
    void initLoadsAndValidatesAllDeclaredPrompts() throws Exception {
        var promptManagement = newPromptManagement();

        // 不抛异常即代表 Constant.Prompts 中每个声明都能在 classpath:/prompts 下找到对应 .txt
        promptManagement.init();

        assertThat(promptManagement.getPrompt(Constant.Prompts.RESEARCH_PLANNER_SYSTEM)).isNotBlank();
    }

    @Test
    void validationRejectsMissingDeclaredPrompts() {
        // 空加载集：所有声明都缺失。异常信息必须点名缺失项，便于定位是哪个名字写错/文件没打包
        assertThatThrownBy(() -> PromptManagement.validateDeclaredPrompts(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(Constant.Prompts.RESEARCH_PLANNER_SYSTEM)
                .hasMessageContaining(Constant.Prompts.QUALITY_REVIEWER);
    }

    /**
     * 记忆栅栏收口契约：状态模板首行与 {@link ReActBaseAgent#MEMORY_FENCE_START} 成对，
     * 任一侧被改动都会让历史落到栅栏外。
     */
    @Test
    void statusTemplatesStartWithMemoryFenceEnd() throws Exception {
        var promptManagement = newPromptManagement();
        promptManagement.init();

        assertThat(promptManagement.getPrompt(Constant.Prompts.PLANNING_STATUS_CONTEXT))
                .startsWith("[任务历史记忆到此结束]");
        assertThat(promptManagement.getPrompt(Constant.Prompts.BROWSER_STATUS_CONTEXT))
                .startsWith("[任务历史记忆到此结束]");
    }

    /**
     * 报告完整性是审核的阻断项：截断/缺章不得因"目录里有"而推定通过。
     */
    @Test
    void reviewerPromptTreatsIncompleteReportAsBlocking() throws Exception {
        var promptManagement = newPromptManagement();
        promptManagement.init();

        var prompt = promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER);
        assertThat(prompt).contains("报告不完整");
        assertThat(prompt).contains("不得推定完整");
        assertThat(prompt).contains("截断");
    }

    /**
     * done.text 契约：文件引用即完整交付，但必须列出未交付部分；不完整时 success=false。
     */
    @Test
    void plannerPromptDeclaresFileReferenceAsCompleteDelivery() throws Exception {
        var promptManagement = newPromptManagement();
        promptManagement.init();

        var prompt = promptManagement.getPrompt(Constant.Prompts.RESEARCH_PLANNER_SYSTEM);
        assertThat(prompt).contains("文件引用即视为完整交付");
        assertThat(prompt).contains("未完整交付");
        assertThat(prompt).contains("success=false");
    }

    @Test
    void getPromptThrowsOnUnknownName() throws Exception {
        var promptManagement = newPromptManagement();
        promptManagement.init();

        assertThatThrownBy(() -> promptManagement.getPrompt("NoSuchPrompt"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NoSuchPrompt");
    }
}
