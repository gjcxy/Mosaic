package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.BaseAgent;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Planner 结果摘要：
 * 1. Reviewer 审核 JSON 提取 passed/score/摘要/前 2 条建议，供返修规划使用
 * 2. latestBatchSummary / strInStatus 优先使用 summary，而不是把结果截成 20/400 字节
 * 3. 非审核结果超长时给出"摘要截断"标记
 */
class PlannerSummaryTest {

    private static final String REVIEW_JSON = """
            {"current_state":{"evaluation_previous_goal":"审核不通过","memory":"缺第四章","thinking":"结构不完整"},
             "action":[
               {"dimension_score":{"structure":60}},
               {"quality_check":{"passed":false,"overall_score":62,"summary":"存在阻断性问题：缺第四章"}},
               {"revision_suggestions":["必须修复：补第四章结论","必须补充：新增建议章节","可选：调整排版"]}
             ]}
            """;

    @SuppressWarnings("unchecked")
    private List<PlannerNode.SubTaskNode> chain(PlannerNode planner) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("subTaskChain");
        field.setAccessible(true);
        return (List<PlannerNode.SubTaskNode>) field.get(planner);
    }

    @Test
    void reviewerJsonBuildsCompactSummaryWithPassedAndSuggestions() {
        var planner = new PlannerNode(mock(MessageSession.class));

        var summary = planner.buildSummary(AgentTypeEnum.REVIEWER_AGENT, REVIEW_JSON);

        assertThat(summary).contains("passed=false", "score=62", "缺第四章")
                .contains("补第四章结论", "新增建议章节")
                .doesNotContain("调整排版");
    }

    @Test
    void latestBatchSummaryUsesSummaryInsteadOfRawResult() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        planner.generateNext("reviewerAgent", "审核", 4, null);
        var node = chain(planner).get(0);
        node.setResult("超长的原始审核 JSON");
        node.setSummary("passed=false; score=62; 缺第四章");

        var summary = planner.latestBatchSummary(List.of(node));

        assertThat(summary).isEqualTo("[reviewerAgent] 审核:\npassed=false; score=62; 缺第四章");
    }

    @Test
    void strInStatusUsesSummaryAndKeepsTwoHundredChars() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        planner.generateNext("reviewerAgent", "审核", 4, null);
        var node = chain(planner).get(0);
        node.setResult("旧结果");
        node.setSummary("摘".repeat(300));

        var status = node.strInStatus();

        assertThat(status).contains("摘".repeat(200)).contains("已截断").doesNotContain("旧结果");
    }

    @Test
    void longNonReviewResultGetsSummaryTruncationMarker() {
        var planner = new PlannerNode(mock(MessageSession.class));

        var summary = planner.buildSummary(AgentTypeEnum.RESEARCHER_AGENT, "x".repeat(1500));

        assertThat(summary).contains("x".repeat(1000)).contains("摘要截断：原文 1500 字符");
    }

    @Test
    void invalidReviewJsonFallsBackToTextSummary() {
        var planner = new PlannerNode(mock(MessageSession.class));

        var summary = planner.buildSummary(AgentTypeEnum.REVIEWER_AGENT, "不是 JSON 的审核输出");

        assertThat(summary).isEqualTo("不是 JSON 的审核输出");
    }

    /** 测试替身：审核子任务直接返回审核 JSON */
    static class ReviewAgent extends BaseAgent {
        @Override
        protected String solve(String task) {
            return REVIEW_JSON;
        }

        @Override
        public ChatClient chatClient() {
            return null;
        }
    }

    @Test
    void executeNodePopulatesSummary() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        ReflectionTestUtils.setField(planner, "targetTask", "目标任务");
        var prompts = mock(PromptManagement.class);
        when(prompts.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR))
                .thenReturn("target: {targetTask}\nsub: {subTask}\nctx: {context}");
        ReflectionTestUtils.setField(planner, "promptManagement", prompts);
        planner.generateNext("reviewerAgent", "审核报告", 4, null);

        var original = AgentFactory.AGENT_FUNC_MAP.get(AgentTypeEnum.REVIEWER_AGENT);
        AgentFactory.AGENT_FUNC_MAP.put(AgentTypeEnum.REVIEWER_AGENT, session -> new ReviewAgent());
        try {
            planner.executeNode(chain(planner).get(0));
        } finally {
            if (original == null) {
                AgentFactory.AGENT_FUNC_MAP.remove(AgentTypeEnum.REVIEWER_AGENT);
            } else {
                AgentFactory.AGENT_FUNC_MAP.put(AgentTypeEnum.REVIEWER_AGENT, original);
            }
        }

        assertThat(chain(planner).get(0).getSummary())
                .contains("passed=false", "score=62", "补第四章结论");
    }
}
