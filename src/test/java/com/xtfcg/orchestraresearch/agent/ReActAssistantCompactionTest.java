package com.xtfcg.orchestraresearch.agent;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.config.ReActConfig;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 历史 token 预算补充：旧 assistant 消息里的 current_state.thinking/memory 在仍超预算时压缩，
 * 保留 action 参数与最近 N 步原文。
 */
class ReActAssistantCompactionTest {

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

    private static AssistantMessage assistant(String thinking, String memory) {
        var args = "{\"current_state\":{\"evaluation_previous_goal\":\"ok\",\"memory\":\""
                + memory + "\",\"thinking\":\"" + thinking
                + "\"},\"action\":[{\"done\":{\"success\":true,\"text\":\"关键结论\"}}]}";
        return AssistantMessage.builder()
                .content("")
                .properties(Map.of())
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "AgentOutput", args)))
                .build();
    }

    private static UserMessage observation(int i) {
        return new UserMessage("思路'第" + i + "步'的行动结果如下:\n" + "观察数据".repeat(80));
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
    void compactsOldAssistantCurrentStateButKeepsActionAndRecentStep() {
        var agent = agent(600, 1);
        var list = new LinkedList<Message>();
        list.add(new SystemMessage("system"));
        list.add(new UserMessage("task"));
        list.add(new UserMessage(ReActBaseAgent.MEMORY_FENCE_START));
        list.add(assistant("反复思考".repeat(60), "历史记忆".repeat(60)));
        list.add(observation(1));
        var recent = assistant("最近思考".repeat(60), "最近记忆".repeat(60));
        list.add(recent);
        list.add(observation(2));
        list.add(observation(3));
        list.add(new UserMessage("[任务历史记忆到此结束]\nstatus"));

        agent.ensureHistoryBudget(list);

        var oldArgs = ((AssistantMessage) list.get(3)).getToolCalls().get(0).arguments();
        assertThat(oldArgs).contains("历史已压缩").contains("\"action\"").contains("关键结论");
        assertThat(oldArgs.length()).isLessThan(800);
        // 最近一步 assistant 原文保留
        assertThat(((AssistantMessage) list.get(5)).getToolCalls().get(0).arguments())
                .isEqualTo(recent.getToolCalls().get(0).arguments());
    }

    @Test
    void helperSkipsShortOrMalformedAssistantMessages() {
        var shortMessage = assistant("短", "短");
        assertThat(ReActBaseAgent.compactAssistantCurrentState(shortMessage)).isSameAs(shortMessage);

        var malformed = AssistantMessage.builder()
                .content("")
                .properties(Map.of())
                .toolCalls(List.of(new AssistantMessage.ToolCall("c", "function", "AgentOutput", "{not-json")))
                .build();
        assertThat(ReActBaseAgent.compactAssistantCurrentState(malformed)).isSameAs(malformed);

        var noState = AssistantMessage.builder()
                .content("")
                .properties(Map.of())
                .toolCalls(List.of(new AssistantMessage.ToolCall("c", "function", "AgentOutput",
                        "{\"action\":[{\"done\":{\"success\":true,\"text\":\"x\"}}]}")))
                .build();
        assertThat(ReActBaseAgent.compactAssistantCurrentState(noState)).isSameAs(noState);
    }

    @Test
    void compactedArgumentsRemainValidJson() {
        var message = assistant("长思考".repeat(80), "长记忆".repeat(80));

        var compacted = ReActBaseAgent.compactAssistantCurrentState(message);

        assertThat(compacted).isNotSameAs(message);
        var args = ((AssistantMessage) compacted).getToolCalls().get(0).arguments();
        var json = JSONUtil.parseObj(args);
        assertThat(json.getJSONObject("current_state").getStr("thinking")).contains("历史已压缩");
        assertThat(json.getJSONObject("current_state").getStr("memory")).contains("历史已压缩");
        assertThat(json.getJSONArray("action")).isNotEmpty();
    }
}
