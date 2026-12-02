package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.agent.bean.ReActInput;
import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * DeepSeek 等模型可能返回 action 但省略 current_state：
 * 不能因此丢弃整轮动作，否则 Planner 会空转直到步数耗尽。
 */
class ReActMissingStatusTest {

    static class TestAgent extends ReActBaseAgent {
        TestAgent() {
            super(mock(MessageSession.class));
        }

        void register(String name, Function<Map<String, Object>, String> fn) {
            actionRegistry.put(name, fn);
        }

        @Override
        protected String getCurrentStatus() {
            return "status";
        }

        @Override
        protected void addInitInput(List<Message> inputList, String task) {
        }
    }

    @Test
    void executesActionWhenCurrentStateMissing() {
        var agent = new TestAgent();
        var calls = new ArrayList<String>();
        agent.register("searchWeb", params -> {
            calls.add("web:" + params.get("query"));
            return "web-result";
        });

        var action = new LinkedHashMap<String, Object>();
        action.put("searchWeb", Map.of("query", "q"));
        var input = ReActInput.builder().action(List.of(action)).build();

        var history = new LinkedList<Message>();
        history.add(new UserMessage("latest"));
        ReflectionTestUtils.invokeMethod(agent, "agentOutput", input, history,
                AssistantMessage.builder().content("").build());

        assertThat(calls).containsExactly("web:q");
        assertThat(history.get(history.size() - 1).getText()).contains("web-result");
    }
}
