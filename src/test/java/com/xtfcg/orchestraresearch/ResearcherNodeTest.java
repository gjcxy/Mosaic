package com.xtfcg.orchestraresearch;

import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.node.ResearcherNode;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ResearcherNode 测试：
 * 1. 动作注册表必须包含 done、searchWeb、searchKnowledgeBase（工具经 toolCallbackProvider 并入 schema/注册表）
 * 2. 研究员不应注册规划器动作 generateNext（独立 schema 隔离职责）
 * 3. prompt 装配正确：system 使用采集规则、user 模板占位符被真实替换
 */
@SpringBootTest(properties = {"AGENT_API_KEY=dummy-key-for-test", "TAVILY_API_KEY=dummy-key-for-test"})
class ResearcherNodeTest {

    @Resource
    private ApplicationContext applicationContext;

    private final MessageSession session = new MessageSession() {
        @Override
        public void receiveMessages(DialogMessageDTO messageDTO) {
        }

        @Override
        public String readMessage() {
            return "";
        }

        @Override
        public void sendMessage(String msg) {
        }

        @Override
        public void sendMessage(DialogMessageDTO messageDTO) {
        }
    };

    private ResearcherNode newNode() {
        ResearcherNode node = (ResearcherNode) applicationContext.getBean("ResearcherAgent", session);
        // 与 reActSolve() 一致：solve 前会调用 initActionMap() 重新绑定动作
        try {
            Method init = ReActBaseAgent.class.getDeclaredMethod("initActionMap");
            init.setAccessible(true);
            init.invoke(node);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return node;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Function<Map<String, Object>, String>> actionRegistry(Object agent) throws Exception {
        Field field = ReActBaseAgent.class.getDeclaredField("actionRegistry");
        field.setAccessible(true);
        return (Map<String, Function<Map<String, Object>, String>>) field.get(agent);
    }

    @Test
    void actionRegistryContainsSearchToolsAndDone() throws Exception {
        Map<String, Function<Map<String, Object>, String>> registry = actionRegistry(newNode());
        assertTrue(registry.containsKey("done"), "done 动作必须注册");
        assertTrue(registry.containsKey("searchWeb"), "searchWeb 动作必须注册");
        assertTrue(registry.containsKey("searchKnowledgeBase"), "searchKnowledgeBase 动作必须注册");
        assertFalse(registry.containsKey("generateNext"), "研究员不应注册规划器动作 generateNext");
    }

    @Test
    void promptAssemblyIsCorrect() throws Exception {
        ResearcherNode node = newNode();
        Method method = ResearcherNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        method.setAccessible(true);
        List<Message> inputList = new LinkedList<>();
        method.invoke(node, inputList, "收集新能源汽车市场数据");

        // 第一条应为系统消息（采集规则），且描述可用工具
        assertInstanceOf(SystemMessage.class, inputList.get(0));
        assertTrue(inputList.get(0).getText().contains("研究数据采集助手"), "system 应为 BrowserCollectorSystem 采集规则");
        assertTrue(inputList.get(0).getText().contains("searchWeb"), "system 应描述 searchWeb 工具");

        // 第二条应为用户消息（研究主题），占位符必须被替换
        String userText = inputList.get(1).getText();
        assertTrue(userText.contains("收集新能源汽车市场数据"), "研究主题应写入用户消息");
        assertFalse(userText.contains("{task}"), "占位符 {task} 必须被替换");
    }
}
