package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 修复 Planner 把待执行子任务误判为“空返回”的语义问题：
 * 1. 同轮连续 generateNext 时，前一个待执行节点不得显示为“执行结果: null”
 * 2. strInStatus 对 PENDING 节点明确标出待执行，不再输出 resultStep:-1
 * 3. 存在上一轮遗留的待执行节点时，拒绝继续追加规划（防队列积压）
 */
class PlannerPendingSemanticsTest {

    @SuppressWarnings("unchecked")
    private static List<PlannerNode.SubTaskNode> chain(PlannerNode planner) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("subTaskChain");
        field.setAccessible(true);
        return (List<PlannerNode.SubTaskNode>) field.get(planner);
    }

    @Test
    void chainedGenerateNextOnPendingNodeDoesNotReportNullResult() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));

        planner.generateNext("researcherAgent", "任务A", 4, "g1");
        var second = planner.generateNext("researcherAgent", "任务B", 4, "g1");

        assertThat(second).contains("任务A", "任务B", "尚未执行")
                .doesNotContain("执行结果")
                .doesNotContain("null");
        assertThat(chain(planner)).hasSize(2);

        // 执行完成后的节点仍按原有“执行结果”格式回显
        var secondNode = chain(planner).get(1);
        secondNode.setResult("任务B的结果");
        secondNode.setStatus(PlanItemStatus.DONE);
        secondNode.setResultStep(2);
        var third = planner.generateNext("analystAgent", "分析任务", 4, null);
        assertThat(third).contains("执行结果", "任务B的结果", "分析任务");
    }

    @Test
    void strInStatusMarksPendingWithoutNegativeResultStep() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        planner.generateNext("researcherAgent", "待执行采集", 4, null);
        var node = chain(planner).get(0);

        var pendingStatus = node.strInStatus();

        assertThat(pendingStatus).contains("Status:PENDING", "待执行（尚未执行）")
                .doesNotContain("resultStep:-1");

        node.setResult("采集结果");
        node.setSummary("采集摘要");
        node.setStatus(PlanItemStatus.DONE);
        node.setResultStep(2);
        var doneStatus = node.strInStatus();
        assertThat(doneStatus).contains("Status:DONE", "采集摘要", "resultStep:2")
                .doesNotContain("待执行（尚未执行）");
    }

    @Test
    void rejectsNewPlanningWhileOlderPendingNodesExist() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        planner.generateNext("researcherAgent", "上一轮任务", 4, null);
        // 模拟进入下一轮规划（上一轮节点仍为 PENDING）
        ReflectionTestUtils.setField(planner, "currentStep", 2);

        var rejected = planner.generateNext("researcherAgent", "新任务", 4, null);

        assertThat(rejected).contains("待执行", "等待");
        assertThat(chain(planner)).hasSize(1);
    }

    @Test
    void allowsSameRoundPlanningWithPendingBatchMembers() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));

        planner.generateNext("researcherAgent", "采集A", 4, "g1");
        var result = planner.generateNext("researcherAgent", "采集B", 4, "g1");

        assertThat(result).doesNotContain("等待其执行完成后");
        assertThat(chain(planner)).hasSize(2);
    }
}
