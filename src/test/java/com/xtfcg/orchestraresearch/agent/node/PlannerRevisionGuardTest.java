package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 返修额度守卫：审核后的返修受 maxRevisionRounds 限制；
 * 门禁格式返工（writerAgent 报告契约校验失败）不占返修额度，但有独立的 maxContractRetries 上限。
 */
class PlannerRevisionGuardTest {

    private static PlannerNode planner() {
        var planner = new PlannerNode(mock(MessageSession.class));
        ReflectionTestUtils.setField(planner, "maxRevisionRounds", 2);
        ReflectionTestUtils.setField(planner, "maxContractRetries", 2);
        return planner;
    }

    @SuppressWarnings("unchecked")
    private static List<PlannerNode.SubTaskNode> chain(PlannerNode planner) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("subTaskChain");
        field.setAccessible(true);
        return (List<PlannerNode.SubTaskNode>) field.get(planner);
    }

    private static PlannerNode.SubTaskNode node(String agent, String result, String summary) {
        return PlannerNode.SubTaskNode.builder()
                .agent(agent)
                .subTask("task")
                .result(result)
                .summary(summary)
                .build();
    }

    private static PlannerNode.SubTaskNode writerFailure() {
        return node("writerAgent", "WriterNode 报告契约校验失败：缺少独立证据强度列", "");
    }

    private static PlannerNode.SubTaskNode writerSuccess(String id) {
        return node("writerAgent", "报告文件ID:" + id, "");
    }

    private static PlannerNode.SubTaskNode reviewFailure() {
        return node("reviewerAgent", "{\"quality_check\":{\"passed\":false}}",
                "审核结果: passed=false, score=68");
    }

    private static PlannerNode.SubTaskNode reviewFailureWithItems() {
        return node("reviewerAgent",
                "{\"quality_check\":{\"passed\":false},"
                        + "\"revision_items\":["
                        + "{\"id\":\"R1\",\"type\":\"must_keep\",\"target\":\"evidence_table\","
                        + "\"instruction\":\"保留独立证据强度列\"}]}",
                "审核结果: passed=false, score=68");
    }

    private static PlannerNode.SubTaskNode reviewPass() {
        return node("reviewerAgent", "{\"quality_check\":{\"passed\":true}}",
                "审核结果: passed=true, score=88");
    }

    @Test
    void gateFailuresDoNotConsumeRevisionBudget() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        chain.add(writerFailure());
        chain.add(writerFailure());
        chain.add(writerSuccess("initial"));
        chain.add(reviewFailure());

        assertThat(planner.revisionCount()).isZero();
        assertThat(planner.checkWriterDispatch("writerAgent")).isNull();

        chain.add(writerSuccess("revision-1"));
        chain.add(reviewFailure());
        assertThat(planner.revisionCount()).isEqualTo(1);
        assertThat(planner.checkWriterDispatch("writerAgent")).isNull();

        chain.add(writerSuccess("revision-2"));
        chain.add(reviewFailure());
        assertThat(planner.revisionCount()).isEqualTo(2);
        assertThat(planner.checkWriterDispatch("writerAgent")).contains("返修次数已达上限");
    }

    @Test
    void reviewPassDoesNotCountAsRevision() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        chain.add(writerSuccess("initial"));
        chain.add(reviewPass());

        assertThat(planner.revisionCount()).isZero();
        assertThat(planner.checkWriterDispatch("writerAgent")).isNull();
    }

    @Test
    void contractRetryIsAllowedWithinCap() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        chain.add(writerFailure());
        chain.add(writerFailure());

        // 初始失败 + 1 次重试失败：下一次格式返工仍允许
        assertThat(planner.checkWriterDispatch("writerAgent")).isNull();
    }

    @Test
    void contractRetryCapApplies() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        chain.add(writerFailure());
        chain.add(writerFailure());
        chain.add(writerFailure());

        // 初始失败 + 2 次重试失败：第三次重试被拒绝
        assertThat(planner.checkWriterDispatch("writerAgent")).contains("格式返工已达上限");
    }

    @Test
    void absoluteWriterCapPreventsUnboundedRetries() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        // maxRevisionRounds=2、maxContractRetries=2 → 安全上限 (1+2)*(1+2)=9
        for (int i = 0; i < 9; i++) {
            chain.add(writerSuccess("report-" + i));
        }

        assertThat(planner.checkWriterDispatch("writerAgent")).contains("安全上限");
    }

    @Test
    void appendsRevisionItemsFromFailedReview() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        chain.add(writerSuccess("initial"));
        chain.add(reviewFailureWithItems());

        planner.generateNext("writerAgent", "返修", 4, null);

        var last = chain.get(chain.size() - 1);
        assertThat(last.getSubTask())
                .contains("REVISION_ITEMS:")
                .contains("\"target\":\"evidence_table\"");
    }

    @Test
    void doesNotAppendItemsWhenReviewPassed() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        chain.add(writerSuccess("initial"));
        chain.add(reviewPass());

        planner.generateNext("writerAgent", "补充说明", 4, null);

        assertThat(chain.get(chain.size() - 1).getSubTask()).doesNotContain("REVISION_ITEMS:");
    }

    @Test
    void nonWriterDispatchIsNeverBlocked() throws Exception {
        var planner = planner();
        var chain = chain(planner);
        chain.add(reviewFailure());
        chain.add(writerSuccess("revision-1"));
        chain.add(reviewFailure());
        chain.add(writerSuccess("revision-2"));
        chain.add(reviewFailure());

        assertThat(planner.checkWriterDispatch("researcherAgent")).isNull();
    }
}
