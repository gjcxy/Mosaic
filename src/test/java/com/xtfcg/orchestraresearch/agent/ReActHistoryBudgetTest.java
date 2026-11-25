package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.config.ReActConfig;
import com.xtfcg.orchestraresearch.memory.TokenEstimator;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * ReAct 历史 token 预算：超预算时压缩旧观察，保留系统/任务/栅栏/状态与最近 N 步原文。
 */
class ReActHistoryBudgetTest {

    static class TestAgent extends ReActBaseAgent {
        TestAgent() {
            super(mock(MessageSession.class));
        }

        @Override
        protected String getCurrentStatus() {
            return "status";
        }

        @Override
        protected void addInitInput(List<Message> inputList, String task) {
        }
    }

    private static UserMessage observation(int i) {
        return new UserMessage("思路'第" + i + "步'的行动结果如下:\n" + "数据".repeat(300));
    }

    private static LinkedList<Message> history(int observations) {
        var list = new LinkedList<Message>();
        list.add(new SystemMessage("system"));
        list.add(new UserMessage("task"));
        list.add(new UserMessage(ReActBaseAgent.MEMORY_FENCE_START));
        for (int i = 0; i < observations; i++) {
            list.add(observation(i));
        }
        list.add(new UserMessage("[任务历史记忆到此结束]\n当前状态"));
        return list;
    }

    private static TestAgent agent(int budget, int keepRecent) {
        var agent = new TestAgent();
        var config = new ReActConfig();
        config.setHistoryTokenBudget(budget);
        config.setKeepRecentSteps(keepRecent);
        ReflectionTestUtils.setField(agent, "reActConfig", config);
        return agent;
    }

    @Test
    void compressesOldObservationsToBudget() {
        var agent = agent(1500, 1);
        var list = history(4);

        int before = TokenEstimator.estimate(list);
        agent.ensureHistoryBudget(list);
        int after = TokenEstimator.estimate(list);

        assertThat(before).isGreaterThan(1500);
        assertThat(after).isLessThanOrEqualTo(1500).isLessThan(before);
        // 最早 3 步压缩，最近 1 步保留原文
        assertThat(list.get(3).getText()).contains("[历史观察已压缩");
        assertThat(list.get(4).getText()).contains("[历史观察已压缩");
        assertThat(list.get(5).getText()).contains("[历史观察已压缩");
        assertThat(list.get(6).getText()).doesNotContain("[历史观察已压缩").contains("数据");
        // 系统/任务/栅栏/状态消息不被删除
        assertThat(list).hasSize(8);
        assertThat(list.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(list.get(1).getText()).isEqualTo("task");
        assertThat(list.get(2).getText()).isEqualTo(ReActBaseAgent.MEMORY_FENCE_START);
        assertThat(list.get(7).getText()).contains("当前状态");
    }

    @Test
    void keepsHistoryWhenUnderBudget() {
        var agent = agent(100_000, 1);
        var list = history(4);
        var original = list.stream().map(Message::getText).toList();

        agent.ensureHistoryBudget(list);

        assertThat(list.stream().map(Message::getText).toList()).isEqualTo(original);
    }

    @Test
    void respectsKeepRecentSteps() {
        var agent = agent(1, 2);
        var list = history(4);

        agent.ensureHistoryBudget(list);

        assertThat(list.get(3).getText()).contains("[历史观察已压缩");
        assertThat(list.get(4).getText()).contains("[历史观察已压缩");
        assertThat(list.get(5).getText()).doesNotContain("[历史观察已压缩").contains("数据");
        assertThat(list.get(6).getText()).doesNotContain("[历史观察已压缩").contains("数据");
    }

    @Test
    void compressionKeepsTruncatedActionJsonIntact() {
        var text = "思路'" + "长思考".repeat(50) + "'的行动结果如下:\n"
                + "{searchWeb={\"query\":\"2024届 计算机专业 就业率 不足50% 辟谣 统计口径\"}}->\""
                + "搜索结果".repeat(100) + "\"";
        // 构造成“截断点落在 query 中间”的场景
        assertThat(text.indexOf("\n{")).isLessThan(200);
        assertThat(text.indexOf("->\"")).isGreaterThan(200);

        var compacted = ReActBaseAgent.compactObservation(text);

        assertThat(compacted).contains("2024届 计算机专业 就业率 不足50% 辟谣 统计口径");
        assertThat(compacted).contains("[历史观察已压缩");
        assertThat(compacted).doesNotContain("搜索结果");
    }

    @Test
    void compressionTruncatesObservationAfterAction() {
        var text = "思路'第1步'的行动结果如下:\n{searchWeb={\"query\":\"q\"}}->\"" + "x".repeat(500);

        var compacted = ReActBaseAgent.compactObservation(text);

        assertThat(compacted).contains("{searchWeb={\"query\":\"q\"}}");
        assertThat(compacted).contains("[历史观察已压缩");
        assertThat(compacted.length()).isLessThan(text.length());
    }
}
