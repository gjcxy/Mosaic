package com.xtfcg.orchestraresearch;

import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.node.PlannerNode;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.context.ContextSection;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * PlannerNode 测试：
 * 1. 动作注册表必须包含 generateNext 和 done（修复前注册表为空，模型输出任何动作都会 NPE）
 * 2. done 动作必须能真正结束循环并返回结果（修复前 done 无法执行，finalResult 恒为 null）
 * 3. prompt 装配正确：system 使用规划规则、user 模板占位符被真实替换
 */
@SpringBootTest(properties = "AGENT_API_KEY=dummy-key-for-test")
class PlannerNodeTest {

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

    /** 带记忆会话标识的会话替身：getId() 决定记忆读写用的 conversationId */
    private MessageSession sessionWithId(String conversationId) {
        return new MessageSession() {
            @Override
            public String getId() {
                return conversationId;
            }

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
    }

    private PlannerNode newPlannerNode() {
        PlannerNode node = (PlannerNode) applicationContext.getBean("planningAgent", session);
        initActionMap(node);
        return node;
    }

    /** 与 reActSolve() 一致：solve 前会调用 initActionMap() 重新绑定动作（含 done 守卫 override） */
    private void initActionMap(PlannerNode node) {
        try {
            Method init = PlannerNode.class.getDeclaredMethod("initActionMap");
            init.setAccessible(true);
            init.invoke(node);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Function<Map<String, Object>, String>> actionRegistry(Object agent) throws Exception {
        Field field = ReActBaseAgent.class.getDeclaredField("actionRegistry");
        field.setAccessible(true);
        return (Map<String, Function<Map<String, Object>, String>>) field.get(agent);
    }

    @Test
    void actionRegistryContainsGenerateNextAndDone() throws Exception {
        Map<String, Function<Map<String, Object>, String>> registry = actionRegistry(newPlannerNode());
        assertTrue(registry.containsKey("generateNext"), "generateNext 动作必须注册");
        assertTrue(registry.containsKey("done"), "done 动作必须注册");
    }

    @Test
    void generateNextRecordsSubTask() throws Exception {
        Map<String, Function<Map<String, Object>, String>> registry = actionRegistry(newPlannerNode());
        Map<String, Object> params = new HashMap<>();
        params.put("agent", "researcherAgent");
        params.put("subTask", "收集新能源汽车市场数据");
        params.put("maxStep", 10);

        String result = (String) registry.get("generateNext").apply(params);
        assertNotNull(result);
        assertTrue(result.contains("收集新能源汽车市场数据"), "执行结果应回显子任务内容");
    }

    @Test
    void doneFinishesLoopWithResult() throws Exception {
        PlannerNode node = newPlannerNode();
        Map<String, Function<Map<String, Object>, String>> registry = actionRegistry(node);

        Map<String, Object> params = new HashMap<>();
        params.put("success", true);
        params.put("text", "规划完成：共拆解 5 个子任务");
        registry.get("done").apply(params);

        Field finalResultField = ReActBaseAgent.class.getDeclaredField("finalResult");
        finalResultField.setAccessible(true);
        assertEquals("规划完成：共拆解 5 个子任务", finalResultField.get(node),
                "done 动作必须把结果写入 finalResult（修复前恒为 null）");
    }

    @Test
    void promptAssemblyIsCorrect() throws Exception {
        PlannerNode node = newPlannerNode();
        Method method = PlannerNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        method.setAccessible(true);
        List<Message> inputList = new LinkedList<>();
        method.invoke(node, inputList, "调研新能源汽车市场");

        // 第一条应为系统消息（规划规则）
        assertInstanceOf(SystemMessage.class, inputList.get(0));
        assertTrue(inputList.get(0).getText().contains("任务规划AI"), "system 应为 ResearchPlannerSystem 规划规则");

        // 第二条应为用户消息（最终任务 + 可选 Agent 列表），占位符必须被替换
        String userText = inputList.get(1).getText();
        assertTrue(userText.contains("调研新能源汽车市场"), "任务应写入用户消息");
        // 可选列表只暴露可派发的执行 Agent：研究员/分析师/作家/审核，不含规划器自身与未注册的监督者
        assertTrue(userText.contains("researcherAgent"), "可选 Agent 列表应包含研究员");
        assertTrue(userText.contains("reviewerAgent"), "可选 Agent 列表应包含审核员");
        assertFalse(userText.contains("planningAgent"), "规划器自身不应出现在可选 Agent 列表");
        assertFalse(userText.contains("supervisorAgent"), "未注册的监督者不应出现在可选 Agent 列表");
        assertFalse(userText.contains("{task}"), "占位符 {task} 必须被替换");
        assertFalse(userText.contains("{agentData}"), "占位符 {agentData} 必须被替换");

        // 第三条必须是记忆栅栏起始标记（历史由 injectDialogueHistory 追加到它之后）
        assertEquals(3, inputList.size(), "初始化消息应为 system + 当前任务 + 记忆栅栏标记");
        assertEquals(ReActBaseAgent.MEMORY_FENCE_START, inputList.get(2).getText(),
                "列表末尾必须是记忆栅栏标记");
    }

    @Test
    void memoryContextIsInjectedInsideMemoryFence() throws Exception {
        PlannerNode node = (PlannerNode) applicationContext.getBean("planningAgent", sessionWithId("conv-fence"));
        TaskMemoryCoordinator coordinator = mock(TaskMemoryCoordinator.class);
        var bundle = ContextBundle.builder().blocks(List.of(ContextBlock.builder()
                .section(ContextSection.RECENT_TURNS)
                .content("用户: 上一轮问题\n助手: 上一轮结果")
                .build())).build();
        when(coordinator.assemble(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyInt())).thenReturn(bundle);
        ReflectionTestUtils.setField(node, "taskMemoryCoordinator", coordinator);
        ReflectionTestUtils.setField(node, "contextProperties", new ContextProperties());
        ReflectionTestUtils.setField(node, "taskMemorySession", MemorySession.builder()
                .conversationId("conv-fence").taskId("task-1").userText("总结刚才的报告").build());

        List<Message> inputList = new LinkedList<>();
        Method addInitInput = PlannerNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        addInitInput.setAccessible(true);
        addInitInput.invoke(node, inputList, "总结刚才的报告");
        Method inject = ReActBaseAgent.class.getDeclaredMethod("injectMemoryContext", List.class);
        inject.setAccessible(true);
        inject.invoke(node, inputList);

        assertEquals(4, inputList.size());
        assertTrue(inputList.get(1).getText().contains("总结刚才的报告"));
        assertEquals(ReActBaseAgent.MEMORY_FENCE_START, inputList.get(2).getText());
        assertInstanceOf(SystemMessage.class, inputList.get(3));
        assertTrue(inputList.get(3).getText().contains("上一轮问题"));
    }

    // ==================== done 守卫接线 ====================

    @Test
    void doneGuardIsWiredThroughActionRegistry() throws Exception {
        PlannerNode node = newPlannerNode();
        var registry = actionRegistry(node);
        var params = new HashMap<String, Object>();
        params.put("agent", "researcherAgent");
        params.put("subTask", "未执行任务");
        params.put("maxStep", 4);
        registry.get("generateNext").apply(params);

        var result = registry.get("done").apply(Map.of("success", true, "text", "规划完成"));

        assertTrue(result.contains("尚未执行"), "done 必须被守卫拦截");
        Field finalResultField = ReActBaseAgent.class.getDeclaredField("finalResult");
        finalResultField.setAccessible(true);
        assertNull(finalResultField.get(node), "未执行子任务时不得结束");
    }
}
