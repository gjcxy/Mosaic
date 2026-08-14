package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.convert.Convert;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.Agent;
import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * 任务规划节点
 * <p>
 * 职责：将用户的研究任务拆解为可执行的子任务链。
 * 通过 ReAct 循环每轮生成一个子任务（generateNext 动作），
 * 子任务链作为状态注入上下文，直到规划完成输出 done 动作。
 */
@Slf4j
public class PlannerNode extends ReActBaseAgent {

    @Resource
    private PromptManagement promptManagement;
    // 注入绑定计划模型（plan-model）的 ChatClient：规划推理使用专用模型，与子 Agent 的执行模型（agent-model）分离
    @Resource(name = ModelConfig.PLAN_AGENT_CLIENT)
    private ChatClient chatClient;
    // 存放agent，key：agentName，value：功能描述
    private final Map<String, String> agentInfo = new HashMap<>();
    // 最近一次子任务的执行结果（当前阶段执行器未接入，记录规划反馈）
    private String latestResult;
    // 目标任务
    private String targetTask;
    // 子任务中间结果
    private final Map<String, String> subTaskMidResult = new ConcurrentHashMap<>();
    // 线程安全的动态数组，用来存储子任务链
    private final CopyOnWriteArrayList<SubTaskNode> subTaskChain = new CopyOnWriteArrayList<>();

    public PlannerNode(MessageSession messageSession) {
        super(messageSession);
        // 注册可用 Agent 列表（规划器只能从该列表中选择执行者）
        for (AgentTypeEnum agentType : AgentTypeEnum.values()) {
            this.agentInfo.put(agentType.getAgentName(), agentType.getDesc());
        }
    }

    @PostConstruct
    void init() {
        // 将需要的智能体名称和描述添加到智能体信息中
        agentInfo.put(AgentTypeEnum.RESEARCHER_AGENT.getAgentName(), AgentTypeEnum.RESEARCHER_AGENT.getDesc());
        agentInfo.put(AgentTypeEnum.ANALYST_AGENT.getAgentName(), AgentTypeEnum.ANALYST_AGENT.getDesc());
        agentInfo.put(AgentTypeEnum.WRITER_AGENT.getAgentName(), AgentTypeEnum.WRITER_AGENT.getDesc());
    }

    @Override
    public String reActSolve(String task) {
        this.subTaskChain.clear();
        this.subTaskMidResult.clear();
        this.targetTask = task;
        return super.reActSolve(task);
    }

    @Override
    protected boolean isStatusSignificantChanged() {
        return true;
    }

    @Override
    protected String getCurrentStatus() {
        // 获取任务链中的最后一个任务，查找对应的Agent进行执行
        this.subTaskChain.stream()
                .reduce((x,y) -> y)
                .ifPresent(last -> {
                    // 获取当前任务
                    String originalTask = last.getSubTask();

                    //  查找对应的智能体，修改最大步数为当前任务的最大步数
                    Function<MessageSession, Agent> agentFunction = AgentFactory.getAgent(AgentTypeEnum.agentNameOf(last.getAgent()));
                    if (ObjectUtil.isEmpty(agentFunction)) {
                        return;
                    }
                    var agent = agentFunction.apply(super.messageSession);
                    if (agent instanceof ReActBaseAgent base) {
                        // 修改任务的最大步数为最后一个任务的最大步数
                        base.resetReActConfig(c -> c.setMaxStep(last.maxStep));
                    }

                    // 将原任务与目标任务合并（生成类 Agent 使用无 done 指令的合并模板）
                    String subTaskWithCtx = agent instanceof GenerationBaseAgent
                            ? this.taskMergingGeneration(targetTask, originalTask, subTaskMidResult)
                            : this.taskMerging(targetTask, originalTask, subTaskMidResult);

                    // 调用智能体，获取结果
                    String result = agent.solveTask(subTaskWithCtx);
                    if (agent instanceof ReActBaseAgent base) {
                        // 设置结果的步数，就是当前的任务步数
                        last.setResultStep(base.getCurrentStep());
                    }
                    // 将结果保存到中间结果中
                    subTaskMidResult.put(originalTask, result);
                    last.setResult(result);
                });

        // 将子任务链中的结果以字符串拼接，拼接格式为：子任务1->子任务2->子任务3
        var chainStr = subTaskChain.stream()
                .map(SubTaskNode::strInStatus)
                .reduce((x,y) -> x + "->" + y)
                .orElse("[Empty]");

        var latestStr = subTaskChain.stream()
                .reduce((x,y) -> y)
                .map(SubTaskNode::getResult)
                .orElse("[Empty]");

        var params = Map.of(
                "stepData", StrUtil.format("{}/{}", super.currentStep, super.reActConfig.getMaxStep()),
                "dateTime", DateUtil.now(),
                "subTaskChain", chainStr,
                "latestResult", latestStr);
        return StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.PLANNING_STATUS_CONTEXT), params);

    }

    private String taskMerging(String targetTask, String subTask, Object context) {
        String prompt = this.promptManagement.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR);
        var params = Map.of(
                "targetTask", targetTask,
                "subTask", subTask,
                "context", Convert.toStr(context)
        );
        return StrUtil.format(prompt, params);
    }

    /**
     * 面向生成类 Agent（分析师/作家）的子任务合并模板：
     * 与 {@link #taskMerging(String, String, Object)} 相同，但不带"使用 done 操作结束"的 ReAct 协议指令
     */
    private String taskMergingGeneration(String targetTask, String subTask, Object context) {
        String prompt = this.promptManagement.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR_GENERATION);
        var params = Map.of(
                "targetTask", targetTask,
                "subTask", subTask,
                "context", Convert.toStr(context)
        );
        return StrUtil.format(prompt, params);
    }

    @Override
    protected void addInitInput(List<Message> inputList, String task) {
        // 系统消息：规划规则（思考-行动-观察循环、JSON 输出格式、子任务拆解规范）
        inputList.add(SystemMessage.builder()
                .text(this.promptManagement.getPrompt(Constant.Prompts.RESEARCH_PLANNER_SYSTEM))
                .build());

        // 用户消息：最终任务 + 可选 Agent 列表（替换模板占位符）
        var param = Map.of(
                Constant.TASK, task,
                Constant.AGENT_DATA, String.valueOf(agentInfo)
        );
        inputList.add(UserMessage.builder()
                .text(StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.RESEARCH_PLANNER_USER_TASK), param))
                .build());

        // 历史记忆起点标记
        inputList.add(UserMessage.builder()
                .text("[你的历史记忆从此处开始]")
                .build());
    }


    /**
     *  生成下一个子任务并加入子任务链
     */
    @Tool(description = "规划下一个子任务节点")
    public String generateNext(@ToolParam(description = "agent名称") String agent,
                               @ToolParam(description = "子任务内容") String subTask,
                               @ToolParam(description = "完成任务的最大步数") int maxStep) {
        var res = subTaskChain.stream()
                .reduce((x,y) -> y) // 获取最后一个元素
                .map(p -> { // 对最后一个任务进行描述，生成了新的子任务
                    var result = "子任务{}的执行结果:\n{}\n基于此结果成功规划下一个子任务节点:{}";
                    return StrUtil.format(result, p.getSubTask(), p.getResult(), subTask);
                })
                // 没有子任务，就生成新的任务
                .orElseGet(() -> StrUtil.format("成功规划下一个子任务节点:{}", subTask));

        // 生成新的子任务节点
        SubTaskNode subTaskNode = SubTaskNode.builder()
                .agent(agent)
                .subTask(subTask)
                .maxStep(maxStep)
                .build();
        // 将子任务加入到任务链
        this.subTaskChain.add(subTaskNode);
        return res;
    }

    @Override
    protected List<ToolCallbackProvider> toolCallbackProvider() {
        // 将当前对象标记为@Tool解析出来，作为工具回调
        return List.of(() -> ToolCallbacks.from(PlannerNode.this));
    }

    /**
     * done 动作：规划完成，结束 ReAct 循环并返回最终结果
     *
     * @param params 动作参数：success、text（最终结果）
     * @return 动作执行结果
     */
    private String done(Map<String, Object> params) {
        var success = Convert.toBool(params.get("success"), false);
        var text = Convert.toStr(params.get("text"), "");
        this.finish(text);
        log.info("🏁 规划完成，success:{}", success);
        return "规划已结束";
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubTaskNode {
        private String agent;
        private String subTask;
        private int maxStep;
        private String result;
        private int resultStep = -1;

        public String strInStatus() {
            return StrUtil.format("[{},Task:{},Result:{},resultStep:{}]",
                    agent,
                    subTask,
                    StrUtil.truncateUtf8(result, 20),
                    resultStep);
        }
    }

    @Override
    public ChatClient chatClient() {
        return this.chatClient;
    }
}
