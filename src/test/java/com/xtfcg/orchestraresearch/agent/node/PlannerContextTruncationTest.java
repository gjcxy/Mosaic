package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 上下文注入截断：
 * 1. 单份材料超限时留下"谁、原文多长、保留多少"的显式标记，且按字符截断
 * 2. 总上限触发时说明是哪个节点被截、后续节点不再注入
 */
class PlannerContextTruncationTest {

    @SuppressWarnings("unchecked")
    private List<PlannerNode.SubTaskNode> chain(PlannerNode planner) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("subTaskChain");
        field.setAccessible(true);
        return (List<PlannerNode.SubTaskNode>) field.get(planner);
    }

    @Test
    void researcherContextTruncatedWithMarkerAndCharLimit() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        planner.generateNext("researcherAgent", "采集A", 4, null);
        chain(planner).get(0).setResult("数据".repeat(1000)); // 2000 字符
        planner.generateNext("analystAgent", "分析A", 4, null);
        chain(planner).get(1).setResult("分析".repeat(1000));
        planner.generateNext("writerAgent", "撰写", 4, null);

        var context = planner.buildContext(AgentTypeEnum.WRITER_AGENT);

        // writer 拿 researcher 600 字符：按字符而不是 UTF-8 字节
        assertThat(context).contains("[已省略：researcherAgent「采集A」")
                .contains("原文 2000 字符");
        assertThat(context).contains("数据".repeat(300));
        assertThat(context).doesNotContain("数据".repeat(301));
        // analyst 仍然全量
        assertThat(context).contains("分析".repeat(1000));
    }

    @Test
    void totalContextCapMarksNodeAndDropsTail() throws Exception {
        var planner = new PlannerNode(mock(MessageSession.class));
        planner.generateNext("researcherAgent", "超长采集", 4, null);
        chain(planner).get(0).setResult("头".repeat(25_000) + "TAIL_UNIQUE");

        var context = planner.buildContext(AgentTypeEnum.ANALYST_AGENT);

        assertThat(context).contains("上下文达到 20000 字符上限")
                .contains("超长采集")
                .doesNotContain("TAIL_UNIQUE");
        assertThat(context.length()).isLessThan(20_500);
    }
}
