package com.xtfcg.orchestraresearch.agent;

import cn.hutool.json.JSONUtil;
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
 * 同一 action map 里模型偶尔会塞多个工具；
 * ReActBaseAgent 必须全部执行，不能只取第一个 key。
 */
class ReActMultiActionTest {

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

    private static ReActInput input(Map<String, Object> action) {
        var status = new ReActInput.Status();
        status.setThinking("thinking");
        return ReActInput.builder().status(status).action(List.of(action)).build();
    }

    private static String run(TestAgent agent, ReActInput input) {
        var history = new LinkedList<Message>();
        history.add(new UserMessage("latest"));
        ReflectionTestUtils.invokeMethod(agent, "agentOutput", input, history,
                AssistantMessage.builder().content("").build());
        return history.get(history.size() - 1).getText();
    }

    @Test
    void executesAllKeysInSingleActionMap() {
        var agent = new TestAgent();
        var calls = new ArrayList<String>();
        agent.register("searchWeb", params -> {
            calls.add("web:" + params.get("query"));
            return "web-result";
        });
        agent.register("searchKnowledgeBase", params -> {
            calls.add("kb:" + params.get("query"));
            return "kb-result";
        });

        var action = new LinkedHashMap<String, Object>();
        action.put("searchWeb", Map.of("query", "web-q"));
        action.put("searchKnowledgeBase", Map.of("query", "kb-q"));

        var observation = run(agent, input(action));

        assertThat(calls).containsExactly("web:web-q", "kb:kb-q");
        assertThat(observation)
                .contains("searchWeb", "web-result")
                .contains("searchKnowledgeBase", "kb-result");
    }

    @Test
    void executesSingleKeyActionAsBefore() {
        var agent = new TestAgent();
        var calls = new ArrayList<String>();
        agent.register("searchWeb", params -> {
            calls.add("web:" + params.get("query"));
            return "web-result";
        });

        var action = new LinkedHashMap<String, Object>();
        action.put("searchWeb", Map.of("query", "web-q"));

        var observation = run(agent, input(action));

        assertThat(calls).containsExactly("web:web-q");
        assertThat(observation).contains("searchWeb", "web-result")
                .doesNotContain("searchKnowledgeBase");
    }

    @Test
    void preservesSingleKeyActionHistoryFormat() {
        var agent = new TestAgent();
        agent.register("searchWeb", params -> "web-result");
        var action = JSONUtil.createObj()
                .set("searchWeb", JSONUtil.createObj().set("query", "web-q"));

        var observation = run(agent, input(action));

        // 单 key action 保留原 JSONObject.toString()，不因展开逻辑退化为 Java map 的 "key=value"
        assertThat(observation).contains("{\"searchWeb\":{\"query\":\"web-q\"}}");
    }
}
