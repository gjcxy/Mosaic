package com.xtfcg.orchestraresearch;

import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.node.PlannerNode;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.memory.TaskCheckpoint;
import com.xtfcg.orchestraresearch.memory.TaskCheckpointStore;
import com.xtfcg.orchestraresearch.memory.api.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.ContextSection;
import com.xtfcg.orchestraresearch.memory.api.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.TaskMemoryCoordinator;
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
import static org.mockito.ArgumentMatchers.eq;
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

    /** 与 reActSolve() 一致：solve 前会调用 initActionMap() 重新绑定动作 */
    private void initActionMap(PlannerNode node) {
        try {
            Method init = ReActBaseAgent.class.getDeclaredMethod("initActionMap");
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

    // ==================== 任务断点（检查点） ====================

    private List<PlannerNode.SubTaskNode> readSubTaskChain(PlannerNode node) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("subTaskChain");
        field.setAccessible(true);
        return (List<PlannerNode.SubTaskNode>) field.get(node);
    }

    private void setExecutedIndex(PlannerNode node, int value) throws Exception {
        Field field = PlannerNode.class.getDeclaredField("executedIndex");
        field.setAccessible(true);
        field.setInt(node, value);
    }

    /** 执行一个子任务（agent 名故意用未注册值：executeNode 直接记"未知Agent"，测试无需真实 LLM） */
    private Method executeNodeMethod() throws Exception {
        Method method = PlannerNode.class.getDeclaredMethod("executeNode", PlannerNode.SubTaskNode.class);
        method.setAccessible(true);
        return method;
    }

    /**
     * 生成并执行一个子任务，返回该节点。
     * 注意：PlannerNode 构造时通过 @Resource 注入的对话/断点存储依赖会话 ID，
     * 桩会话必须用 {@link #sessionWithId(String)}（带 conversationId）。
     */
    private PlannerNode.SubTaskNode planAndExecute(PlannerNode node, String registryKey) throws Exception {
        initActionMap(node);
        Map<String, Function<Map<String, Object>, String>> registry = actionRegistry(node);
        Map<String, Object> params = new HashMap<>();
        params.put("agent", "nonexistentAgent");
        params.put("subTask", registryKey);
        params.put("maxStep", 4);
        registry.get("generateNext").apply(params);
        var chain = readSubTaskChain(node);
        var newNode = chain.get(chain.size() - 1);
        executeNodeMethod().invoke(node, newNode);
        return newNode;
    }

    /**
     * 每个子任务执行完成后写检查点：中断（500/断线/取消）后可据此续跑。
     */
    @Test
    void subTaskExecutionPersistsCheckpoint() throws Exception {
        PlannerNode node = (PlannerNode) applicationContext.getBean("planningAgent", sessionWithId("conv-cp"));
        TaskCheckpointStore store = mock(TaskCheckpointStore.class);
        ReflectionTestUtils.setField(node, "taskCheckpointStore", store);
        // 真实流程由 reActSolve 先设置 targetTask；这里手工补齐（守卫依赖它非空）
        ReflectionTestUtils.setField(node, "targetTask", "收集数据");

        var node0 = planAndExecute(node, "收集数据");
        node0.setResult("已收集到完整数据");

        Method save = PlannerNode.class.getDeclaredMethod("saveCheckpoint", boolean.class);
        save.setAccessible(true);
        save.invoke(node, false);

        var captor = org.mockito.ArgumentCaptor.forClass(TaskCheckpoint.class);
        org.mockito.Mockito.verify(store).save(eq("conv-cp"), captor.capture());
        var checkpoint = captor.getValue();
        assertEquals("收集数据", checkpoint.getTargetTask(), "检查点的任务应为原始任务");
        assertEquals(1, checkpoint.getSubTaskChain().size());
        assertFalse(checkpoint.isFinished(), "中断保存的检查点不能标记为已完成");
        assertEquals("已收集到完整数据", checkpoint.getSubTaskChain().get(0).getResult());
    }

    /** 未完成检查点注入：让模型知道上次任务做到了哪、可续跑 */
    @Test
    void pendingCheckpointIsInjectedAfterFence() throws Exception {
        PlannerNode node = (PlannerNode) applicationContext.getBean("planningAgent", sessionWithId("conv-resume"));
        var done = new TaskCheckpoint.SubTaskSnapshot();
        done.setAgent("researcherAgent");
        done.setSubTask("收集数据");
        done.setResult("已完成第一部分");
        var pending = new TaskCheckpoint.SubTaskSnapshot();
        pending.setAgent("analystAgent");
        pending.setSubTask("分析数据");
        var checkpoint = new TaskCheckpoint();
        checkpoint.setTargetTask("调研新能源汽车市场");
        checkpoint.setSubTaskChain(List.of(done, pending));
        checkpoint.setExecutedIndex(1);
        checkpoint.setFinished(false);

        TaskCheckpointStore store = mock(TaskCheckpointStore.class);
        when(store.find("conv-resume")).thenReturn(checkpoint);
        ReflectionTestUtils.setField(node, "taskCheckpointStore", store);

        List<Message> inputList = new LinkedList<>();
        Method addInitInput = PlannerNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        addInitInput.setAccessible(true);
        addInitInput.invoke(node, inputList, "继续执行任务");

        // system → 当前任务 → 栅栏 → 断点注入（历史由 injectDialogueHistory 追加在最后）
        assertEquals(4, inputList.size());
        assertInstanceOf(SystemMessage.class, inputList.get(3));
        String text = inputList.get(3).getText();
        assertTrue(text.contains("上次任务进度"), "断点文本要有明确标识");
        assertTrue(text.contains("调研新能源汽车市场"), "断点要带原始任务");
        assertTrue(text.contains("已完成（不要重跑）"), "断点要说明完成进度并声明不重跑");
        assertTrue(text.contains("收集数据"), "断点要列已完成子任务");
        assertTrue(text.contains("未完成（从第一个未完成子任务接续）"), "断点要指引接续入口");
        assertTrue(text.contains("分析数据"), "断点要列未完成子任务");
        assertTrue(text.contains("不是当前任务"), "断点要声明语义（可续跑/可忽略）");
    }

    /** 已完成（done 收尾）的检查点不再注入：避免把完成的任务误判成待续跑 */
    @Test
    void finishedCheckpointIsNotInjected() throws Exception {
        PlannerNode node = (PlannerNode) applicationContext.getBean("planningAgent", sessionWithId("conv-done"));
        var checkpoint = new TaskCheckpoint();
        checkpoint.setTargetTask("上一个已完成的调研");
        checkpoint.setSubTaskChain(List.of());
        checkpoint.setFinished(true);

        TaskCheckpointStore store = mock(TaskCheckpointStore.class);
        when(store.find("conv-done")).thenReturn(checkpoint);
        ReflectionTestUtils.setField(node, "taskCheckpointStore", store);

        List<Message> inputList = new LinkedList<>();
        Method addInitInput = PlannerNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        addInitInput.setAccessible(true);
        addInitInput.invoke(node, inputList, "新的调研任务");

        assertEquals(3, inputList.size(), "已完成的检查点不注入（保持 system + 任务 + 栅栏）");
    }

    /** 无检查点时（首次任务）不注入 */
    @Test
    void noCheckpointInjectsNothing() throws Exception {
        PlannerNode node = (PlannerNode) applicationContext.getBean("planningAgent", sessionWithId("conv-new"));
        TaskCheckpointStore store = mock(TaskCheckpointStore.class);
        ReflectionTestUtils.setField(node, "taskCheckpointStore", store);

        List<Message> inputList = new LinkedList<>();
        Method addInitInput = PlannerNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        addInitInput.setAccessible(true);
        addInitInput.invoke(node, inputList, "首次任务");

        assertEquals(3, inputList.size());
    }

    /** 会话对象无 ID（测试替身场景）时不读写检查点，不抛异常 */
    @Test
    void checkpointSkippedWhenNoConversationId() throws Exception {
        PlannerNode node = newPlannerNode();
        TaskCheckpointStore store = mock(TaskCheckpointStore.class);
        ReflectionTestUtils.setField(node, "taskCheckpointStore", store);

        List<Message> inputList = new LinkedList<>();
        Method addInitInput = PlannerNode.class.getDeclaredMethod("addInitInput", List.class, String.class);
        addInitInput.setAccessible(true);
        addInitInput.invoke(node, inputList, "任务");
        Method save = PlannerNode.class.getDeclaredMethod("saveCheckpoint", boolean.class);
        save.setAccessible(true);
        save.invoke(node, false);

        assertEquals(3, inputList.size());
        org.mockito.Mockito.verify(store, org.mockito.Mockito.never())
                .save(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
