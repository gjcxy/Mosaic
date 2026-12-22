package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.memory.api.context.MemoryContextRenderer;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.SessionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.TaskMemoryCoordinator;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.io.resource.ResourceUtil;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.agent.bean.ReActInput;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.config.ReActConfig;
import com.xtfcg.orchestraresearch.llm.gateway.LlmCallContextHolder;
import com.xtfcg.orchestraresearch.memory.TokenEstimator;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.Resource;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
public abstract class ReActBaseAgent extends BaseAgent{

    public static final String AGENT_OUTPUT_METHOD = "AgentOutput";

    /**
     * 记忆栅栏起始标记：addInitInput 的列表末尾必须放它，历史对话追加在其后；
     * 动态记忆块置于历史尾部、当前状态之前，保证 system/task/已有历史构成稳定前缀。
     * 与状态模板首行的"[任务历史记忆到此结束]"成对圈出记忆区，改字需同步两处模板。
     */
    public static final String MEMORY_FENCE_START = "[你的历史记忆从此处开始]";
    // 历史压缩标记与每条旧观察保留的字符数
    private static final String COMPACTED_OBSERVATION_MARKER = "[历史观察已压缩";
    private static final int COMPACTED_OBSERVATION_KEEP_CHARS = 200;
    // 旧 assistant 消息 current_state 的压缩标记与保留字符数（超出预算时才触发，最近步骤保留原文）
    private static final String COMPACTED_ASSISTANT_MARKER = "…[历史已压缩]";
    private static final int COMPACTED_THINKING_KEEP_CHARS = 80;
    private static final int COMPACTED_MEMORY_KEEP_CHARS = 120;

    @Resource
    protected ReActConfig reActConfig;
    @Resource(name = ModelConfig.MAIN_AGENT_MODEL_CONFIG)
    private ModelConfig.BaseModelConfig modelConfig;
    // 注入 AiConfig 中定义的 chatClient（绑定 mainAgentModel）
    @Resource(name = "chatClient")
    private ChatClient chatClient;
    // 统一记忆入口（入口 Agent 启用；子 Agent 不启用，避免污染会话记忆）
    @Resource
    protected TaskMemoryCoordinator taskMemoryCoordinator;
    @Resource
    private ContextProperties contextProperties;
    protected MemorySession taskMemorySession;
    private SystemMessage memoryContextMessage;
    /** 记忆开关：仅入口 Agent（Planner）启用；子 Agent 与入口共用会话对象，开启会把子任务污染进对话历史 */
    private boolean dialogueMemoryEnabled;

    public void setDialogueMemoryEnabled(boolean dialogueMemoryEnabled) {
        this.dialogueMemoryEnabled = dialogueMemoryEnabled;
    }

    @Getter
    protected int currentStep = 1;

    /**
     * 实际消耗的 ReAct 步数：currentStep 是下一步指针（done 后为 k+1），至少记 1 步。
     */
    public int consumedSteps() {
        return Math.max(1, currentStep - 1);
    }

    protected MessageSession messageSession;
    // 是否停止标识
    private boolean agentStop = false;
    // 最终结果
    private String finalResult;

    // 定义动作映射，key为动作名称，value为动作执行函数（key：参数，value：执行返回值）
    // 由子类在 initActionMao() 中注册，与传入的 schema 中的 action 定义一一对应
    protected final Map<String, Function<Map<String, Object>, String>> actionRegistry = new HashMap<>();
    // 工具定义
    private DefaultToolDefinition toolDefinition;
    // 工具定义结构内容
    private String toolSchema;

    public ReActBaseAgent(MessageSession messageSession) {
        this(messageSession, "schema/schemaBaseReAct.json");
    }

    public ReActBaseAgent(MessageSession messageSession, String toolSchemaPath) {
        this.messageSession = messageSession;
        this.toolSchema = ResourceUtil.readStr(toolSchemaPath, StandardCharsets.UTF_8);
        this.refreshToolDefinition();
    }

    @Override
    protected String solve(String task) {
        return this.reActSolve(task);
    }

    public String reActSolve(String task) {
        // 初始化当前步骤
        this.currentStep = 1;
        // 初始化动作列表
        this.initActionMap();
        // 统一记忆：开始任务（生成 taskId、根分区、恢复视图）
        this.taskMemorySession = this.beginMemory(task);
        // 观测上下文：补任务与 Agent 标识（会话/用户由入口写入）
        LlmCallContextHolder.update(ctx -> ctx.withTask(
                this.taskMemorySession == null ? ctx.taskId() : this.taskMemorySession.getTaskId(), name()));
        this.memoryContextMessage = null;
        // 定义输入消息列表
        List<Message> inputList = new LinkedList<>();
        // 将当前任务加入到列表中
        this.addInitInput(inputList, task);
        // 首次装配记忆区（栅栏之后）
        this.injectMemoryContext(inputList);

        // 定义token计数器
        var tokenCount = new AtomicLong(0L);

        try {
            // 如果没有标记为停止，并且当前的步骤小于等于最大步骤，且未收到取消请求
            while (!this.agentStop && this.currentStep <= this.reActConfig.getMaxStep() && !this.sessionCancelled()) {
                this.buildCurrentParse(inputList);
                // 每次 LLM 调用前重装配：工作记忆随子任务执行变化；
                // 记忆块放在历史之后、当前状态之前，避免动态内容击穿前缀缓存
                this.injectMemoryContext(inputList, true);
                this.ensureHistoryBudget(inputList);
                this.callingLLM(inputList, tokenCount);
                log.info("step:{},tokenCount:{}", this.currentStep, tokenCount.get());
                log.info("[{}👆]------------------", getClass().getSimpleName());
                this.currentStep++;
            }

            // 取消请求：循环在下一个轮次边界退出，抛取消信号由顶层收尾
            if (this.sessionCancelled()) {
                log.info("[{}] 收到取消请求，任务终止", getClass().getSimpleName());
                throw new TaskCancelledException();
            }

            // 最后一步检查（取消时不强制收尾——任务已被终止，不再发起新的 LLM 调用）
            if (this.currentStep >= this.reActConfig.getMaxStep() && !this.agentStop && !this.sessionCancelled()) {
                String text = """
                        注意，你的执行已达到最大步数限制，请立即使用done操作返回截至到目前的工作成果，
                        需要包含具体的内容，不允许任何省略，最后总结尚未完成的任务并对遇到的问题加以说明
                        """;
                inputList.add(new UserMessage(text));
                this.injectMemoryContext(inputList, true);
                this.ensureHistoryBudget(inputList);
                this.callingLLM(inputList, tokenCount);
            }
            // 任务正常结束：统一保存短期记忆、工作记忆终态、晋升与审计
            this.finishMemory();
            return finalResult;
        } catch (TaskCancelledException e) {
            this.cancelMemory("用户取消");
            throw e;
        } catch (RuntimeException e) {
            this.cancelMemory("任务失败: " + e.getMessage());
            throw e;
        }
    }

    /**
     * 开始任务记忆（仅入口 Agent，conversationId 为空时跳过）。
     */
    MemorySession beginMemory(String task) {
        if (!dialogueMemoryEnabled || taskMemoryCoordinator == null || messageSession == null) {
            return null;
        }
        var conversationId = memoryConversationId();
        if (StrUtil.isBlank(conversationId)) {
            return null;
        }
        try {
            return taskMemoryCoordinator.begin(
                    new SessionStartRequest(conversationId, messageSession.getUserId(), task));
        } catch (Exception e) {
            log.warn("任务记忆初始化失败（本次无记忆）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 装配记忆区 SystemMessage 并放在列表末尾（初始舞台：历史尚未产生，等价于栅栏之后）。
     */
    void injectMemoryContext(List<Message> inputList) {
        injectMemoryContext(inputList, false);
    }

    /**
     * 装配并原位替换记忆区 SystemMessage（TASK 区块不重复注入）。
     * <ul>
     *   <li>内容未变化：保持原 message 位置不动，避免无谓重排；</li>
     *   <li>内容变化：移除旧块并插到列表末尾（beforeTrailingStatus=true 时插在最后一条当前状态之前），
     *       使 system + task + 已有历史 成为一致前缀，提高模型平台前缀缓存命中。</li>
     * </ul>
     */
    void injectMemoryContext(List<Message> inputList, boolean beforeTrailingStatus) {
        if (taskMemorySession == null || taskMemoryCoordinator == null || inputList == null) {
            return;
        }
        try {
            var budget = contextProperties == null ? 0 : contextProperties.getTokenBudget();
            var bundle = taskMemoryCoordinator.assemble(taskMemorySession, budget);
            var text = MemoryContextRenderer.render(bundle);
            if (memoryContextMessage != null && inputList.contains(memoryContextMessage)
                    && StrUtil.equals(memoryContextMessage.getText(), text)) {
                return;
            }
            if (memoryContextMessage != null) {
                inputList.remove(memoryContextMessage);
                memoryContextMessage = null;
            }
            if (StrUtil.isBlank(text)) {
                return;
            }
            var message = new SystemMessage(text);
            var insertAt = beforeTrailingStatus && !inputList.isEmpty()
                    ? inputList.size() - 1 : inputList.size();
            inputList.add(insertAt, message);
            memoryContextMessage = message;
        } catch (Exception e) {
            log.warn("记忆上下文注入失败（本次无记忆区）: {}", e.getMessage());
        }
    }

    /**
     * 正常收尾：保存短期记忆、工作记忆终态、晋升与审计。
     */
    void finishMemory() {
        if (taskMemorySession == null || taskMemoryCoordinator == null) {
            taskMemorySession = null;
            memoryContextMessage = null;
            return;
        }
        try {
            taskMemoryCoordinator.onTaskFinished(taskMemorySession, TaskOutcome.builder()
                    .finalResult(finalResult)
                    .status(taskStatus())
                    .build());
        } catch (Exception e) {
            log.warn("任务记忆收尾失败（不影响结果）: {}", e.getMessage());
        } finally {
            taskMemorySession = null;
            memoryContextMessage = null;
        }
    }

    /**
     * 任务正常返回时的终态：默认成功；Planner 按 done.success 覆盖。
     */
    protected TaskStatus taskStatus() {
        return TaskStatus.SUCCEEDED;
    }

    /**
     * 取消/失败收尾：只写终态与未完成标记，不晋升、不写对话轮次。
     */
    void cancelMemory(String reason) {
        if (taskMemorySession == null || taskMemoryCoordinator == null) {
            taskMemorySession = null;
            memoryContextMessage = null;
            return;
        }
        try {
            taskMemoryCoordinator.onTaskCancelled(taskMemorySession, reason);
        } catch (Exception e) {
            log.warn("任务记忆取消收尾失败（不影响结果）: {}", e.getMessage());
        } finally {
            taskMemorySession = null;
            memoryContextMessage = null;
        }
    }

    protected void onMemoryStepStarted(PartitionStartRequest request) {
        if (taskMemorySession == null || taskMemoryCoordinator == null || request == null) {
            return;
        }
        try {
            taskMemoryCoordinator.onStepStarted(taskMemorySession, request);
        } catch (Exception e) {
            log.warn("工作记忆步骤初始化失败（任务继续）: {}", e.getMessage());
        }
    }

    protected void onMemoryStepCompleted(PartitionWrite write) {
        if (taskMemorySession == null || taskMemoryCoordinator == null || write == null) {
            return;
        }
        try {
            taskMemoryCoordinator.onStepCompleted(taskMemorySession, write);
        } catch (Exception e) {
            log.warn("工作记忆步骤写入失败（任务继续）: {}", e.getMessage());
        }
    }

    /**
     * 记忆的 conversationId：会话对象无上下文（如单元测试替身）时为 null，记忆读写整体跳过。
     */
    private String memoryConversationId() {
        return messageSession == null ? null : messageSession.getId();
    }

    /**
     * 会话是否收到取消请求（协作式取消轮询点）。
     * 会话对象为 null（如单元测试替身）时视为未取消，与记忆等会话能力同一容错策略。
     */
    private boolean sessionCancelled() {
        return messageSession != null && messageSession.isCancelled();
    }

    protected void refreshToolDefinition() {
        JSONObject jsonObject = JSONUtil.parseObj(this.toolSchema);
        this.toolDefinition = new DefaultToolDefinition(
                jsonObject.getStr("name"),
                jsonObject.getStr("description"),
                jsonObject.getStr("inputSchema"));
    }

    /**
     * 历史 token 预算：超预算时压缩旧观察，保留系统/任务/栅栏/状态与最近 N 步原文。
     */
    void ensureHistoryBudget(List<Message> inputList) {
        if (reActConfig == null || inputList == null || inputList.isEmpty()) {
            return;
        }
        int budget = reActConfig.getHistoryTokenBudget();
        if (budget <= 0) {
            return;
        }
        int before = TokenEstimator.estimate(inputList);
        if (before <= budget) {
            return;
        }

        var observationIndexes = new ArrayList<Integer>();
        for (int i = 0; i < inputList.size(); i++) {
            if (isActionObservation(inputList.get(i))) {
                observationIndexes.add(i);
            }
        }
        int keep = Math.max(1, reActConfig.getKeepRecentSteps());
        int compressible = Math.max(0, observationIndexes.size() - keep);
        int after = before;
        int compressed = 0;
        for (int i = 0; i < compressible && after > budget; i++) {
            int index = observationIndexes.get(i);
            var text = StrUtil.nullToEmpty(inputList.get(index).getText());
            inputList.set(index, new UserMessage(compactObservation(text)));
            compressed++;
            after = TokenEstimator.estimate(inputList);
        }
        int compressedAssistants = 0;
        if (after > budget) {
            var assistantIndexes = new ArrayList<Integer>();
            for (int i = 0; i < inputList.size(); i++) {
                if (inputList.get(i) instanceof AssistantMessage) {
                    assistantIndexes.add(i);
                }
            }
            int compressibleAssistants = Math.max(0, assistantIndexes.size() - keep);
            for (int i = 0; i < compressibleAssistants && after > budget; i++) {
                int index = assistantIndexes.get(i);
                var original = inputList.get(index);
                var compacted = compactAssistantCurrentState(original);
                if (compacted != original) {
                    inputList.set(index, compacted);
                    compressedAssistants++;
                    after = TokenEstimator.estimate(inputList);
                }
            }
        }
        if (after > budget) {
            log.warn("[{}] 历史压缩后仍超预算：{} > {}（压缩 {} 条观察 / {} 条 assistant 摘要）",
                    name(), after, budget, compressed, compressedAssistants);
        } else {
            log.info("[{}] 历史压缩：{} -> {} tokens（预算 {}，压缩 {} 条观察 / {} 条 assistant 摘要）",
                    name(), before, after, budget, compressed, compressedAssistants);
        }
    }

    /**
     * 压缩旧 assistant 消息中的 current_state.thinking/memory（保留 action 与 toolCall 元数据）；
     * 参数非法、无 current_state 或字段未超阈值时原样返回。
     */
    static Message compactAssistantCurrentState(Message message) {
        if (!(message instanceof AssistantMessage assistant)
                || assistant.getToolCalls() == null || assistant.getToolCalls().isEmpty()) {
            return message;
        }
        boolean changed = false;
        var compactedCalls = new ArrayList<AssistantMessage.ToolCall>(assistant.getToolCalls().size());
        for (var call : assistant.getToolCalls()) {
            var args = call.arguments();
            if (StrUtil.isBlank(args) || !args.trim().startsWith("{")) {
                compactedCalls.add(call);
                continue;
            }
            boolean callChanged = false;
            try {
                var json = JSONUtil.parseObj(args);
                var state = json.getJSONObject("current_state");
                if (state == null) {
                    compactedCalls.add(call);
                    continue;
                }
                var thinking = StrUtil.nullToEmpty(state.getStr("thinking"));
                if (!thinking.contains(COMPACTED_ASSISTANT_MARKER)
                        && thinking.length() > COMPACTED_THINKING_KEEP_CHARS) {
                    state.set("thinking", StrUtil.subPre(thinking, COMPACTED_THINKING_KEEP_CHARS)
                            + COMPACTED_ASSISTANT_MARKER);
                    callChanged = true;
                }
                var memory = StrUtil.nullToEmpty(state.getStr("memory"));
                if (!memory.contains(COMPACTED_ASSISTANT_MARKER)
                        && memory.length() > COMPACTED_MEMORY_KEEP_CHARS) {
                    state.set("memory", StrUtil.subPre(memory, COMPACTED_MEMORY_KEEP_CHARS)
                            + COMPACTED_ASSISTANT_MARKER);
                    callChanged = true;
                }
                if (callChanged) {
                    changed = true;
                    compactedCalls.add(new AssistantMessage.ToolCall(
                            call.id(), call.type(), call.name(), json.toString()));
                } else {
                    compactedCalls.add(call);
                }
            } catch (RuntimeException e) {
                compactedCalls.add(call);
            }
        }
        if (!changed) {
            return message;
        }
        return AssistantMessage.builder()
                .content(StrUtil.nullToEmpty(assistant.getText()))
                .properties(Map.of())
                .toolCalls(compactedCalls)
                .build();
    }

    /**
     * 压缩旧观察：优先保留 action 参数，截断 observation 正文。
     * 直接从固定字符位置截断可能切断 action JSON（例如 query 字符串中间），
     * 这里把截断点移到 action 的 ->" 之后，保证历史中的 action 仍可解析。
     */
    static String compactObservation(String text) {
        if (StrUtil.isBlank(text) || text.length() <= COMPACTED_OBSERVATION_KEEP_CHARS) {
            return text;
        }
        int cut = COMPACTED_OBSERVATION_KEEP_CHARS;
        int firstAction = text.indexOf("\n{");
        if (firstAction >= 0 && cut < firstAction) {
            cut = firstAction;
        }
        int lastAction = text.lastIndexOf("\n{", cut);
        if (lastAction >= 0) {
            int separator = text.indexOf("->\"", lastAction);
            if (separator >= 0 && separator + 3 > cut) {
                cut = separator + 3;
            }
        }
        if (cut >= text.length()) {
            return text;
        }
        return text.substring(0, cut)
                + "\n" + COMPACTED_OBSERVATION_MARKER + "：原 " + text.length() + " 字符]";
    }

    private static boolean isActionObservation(Message message) {
        if (!(message instanceof UserMessage)) {
            return false;
        }
        var text = StrUtil.nullToEmpty(message.getText());
        return text.startsWith("思路'") && text.contains("的行动结果如下:");
    }

    /**
     * 调用 LLM；重试、熔断与并发闸门由 LLM 网关统一处理。
     */
    private void callingLLM(List<Message> inputList, AtomicLong tokenCount) {
        ChatResponse chatResponse;
        try {
            DeepSeekChatOptions chatOptions = DeepSeekChatOptions.builder()
                    .internalToolExecutionEnabled(false)
                    // 强制模型输出 AgentOutput 工具调用。
                    // OpenAI 协议下 tool_choice 必须是标准对象结构（字符串仅支持 none/auto/required），
                    // 传 JSON 字符串会被 ARK 等网关拒绝
                    .toolChoice(DeepSeekApi.ChatCompletionRequest.ToolChoiceBuilder.FUNCTION(AGENT_OUTPUT_METHOD))
                    // 放宽单次输出上限，避免 AgentOutput 的长 JSON 参数被截断（finish_reason=length）
                    .maxTokens(this.reActConfig.getMaxTokens())
                    .build();

            if (modelConfig.isStream()) {
                // 流式调用：收集所有 chunk 后聚合成一个完整响应（可取消订阅——
                // 取消请求到达时中断 HTTP 流并抛 TaskCancelledException，由 reActSolve 收尾）
                var chunks = CancellableStreamCollector.collect(
                        this.chatClient().prompt()
                                .messages(inputList)
                                .toolCallbacks(this.getToolCallbacks())
                                .options(chatOptions)
                                .stream()
                                .chatResponse(),
                        this::sessionCancelled);
                chatResponse = this.mergeStreamingChunks(chunks);
            } else {
                chatResponse = this.chatClient().prompt()
                        .messages(inputList)
                        .toolCallbacks(this.getToolCallbacks())
                        .options(chatOptions)
                        .call()
                        .chatResponse();
            }
        } catch (Exception e) {
            log.error("调用AI大模型时出错！", e);
            throw e instanceof RuntimeException re ? re : new RuntimeException(e);
        }

        // 统计 token 使用量
        Optional.of(chatResponse)
                .map(ChatResponse::getMetadata)
                .map(ChatResponseMetadata::getUsage)
                .map(Usage::getTotalTokens)
                .ifPresent(tokenCount::addAndGet);

        // 记录结束原因，finishReason=length 说明输出被 max_tokens 截断
        Optional.of(chatResponse)
                .map(ChatResponse::getResult)
                .map(Generation::getMetadata)
                .map(metadata -> metadata.getFinishReason())
                .filter(StrUtil::isNotBlank)
                .ifPresent(fr -> log.info("finishReason:{}", fr));

        // 处理响应
        Optional.of(chatResponse)
                .map(ChatResponse::getResult)
                .map(Generation::getOutput)
                .ifPresent(assistantMessage -> this.processResponse(assistantMessage, inputList));
    }

    private void processResponse(AssistantMessage assistantMessage, List<Message> inputList) {
        var text = assistantMessage.getText();
        log.info("开始处理大模型的响应，内容：{}", text);
        if (assistantMessage.hasToolCalls()) {
            if (assistantMessage.getToolCalls().size() > 1) {
                log.warn("找到1个以上的工具执行请求列表:{}", assistantMessage.getToolCalls());
            }

            var tool = CollUtil.getFirst(assistantMessage.getToolCalls());
            if (StrUtil.equalsIgnoreCase(tool.name(), AGENT_OUTPUT_METHOD)) {
                ReActInput reActInput;
                var rawArgs = normalizeToolArguments(tool.arguments());
                try {
                    reActInput = JSONUtil.toBean(rawArgs, ReActInput.class);
                } catch (RuntimeException e) {
                    // JSON 解析失败（通常是输出被截断，也可能是模型生成了非法 JSON）：
                    // 不中断整个任务，将失败反馈给模型，令其在下一轮重新生成完整输出
                    log.error("AgentOutput 参数解析失败，arguments 长度:{}, 尾部内容:{}",
                            rawArgs.length(), StrUtil.subSuf(rawArgs, 300), e);
                    this.retryAfterParseFailure(assistantMessage, tool, inputList);
                    return;
                }
                // 参数整体为 null（如模型输出 "null"）时同样走重试反馈，避免 agentOutput 空指针
                if (reActInput == null) {
                    log.warn("AgentOutput 参数解析为 null，arguments:{}", tool.arguments());
                    this.retryAfterParseFailure(assistantMessage, tool, inputList);
                    return;
                }
                if (reActInput.getStatus() == null) {
                    log.warn("AgentOutput current_state 为空，arguments 长度:{}，内容:{}",
                            rawArgs.length(), StrUtil.subPre(rawArgs, 1000));
                }
                this.agentOutput(reActInput, inputList, assistantMessage);
            } else {
                log.error("未知工具名称:{}", tool.name());
            }
            return;
        }
    }

    /**
     * 部分模型（如 DeepSeek）会把工具参数再包一层 {"arguments": "<json 字符串>"}；
     * 解析前解包，避免 current_state/action 全部为空。
     */
    static String normalizeToolArguments(String raw) {
        var text = StrUtil.nullToEmpty(raw).trim();
        if (!text.startsWith("{")) {
            return text;
        }
        try {
            var json = JSONUtil.parseObj(text);
            if (json.containsKey("current_state") || json.containsKey("action")) {
                return text;
            }
            var inner = json.getStr("arguments");
            if (StrUtil.isNotBlank(inner)
                    && (inner.trim().startsWith("{") || inner.trim().startsWith("["))) {
                return inner;
            }
        } catch (RuntimeException ignored) {
            // 非法 JSON 交给后续解析报错/重试
        }
        return text;
    }

    /**
     * 参数解析失败自愈：保留助手消息与工具调用，追加工具失败响应与重试指令，
     * 让模型在下一轮 ReAct 循环中精简内容后重新生成 AgentOutput 参数。
     * <p>
     * 重试指令必须点名"内容过长被截断、要精简"：原实现只说"重新输出完整 JSON"，
     * 模型会原样重写、以同样的方式再次截断，一步一失败地循环到步数耗尽（表现为任务卡死）。
     */
    private void retryAfterParseFailure(AssistantMessage assistantMessage, AssistantMessage.ToolCall tool, List<Message> inputList) {
        // 删除最新的聊天消息（UserMessage）
        inputList.remove(inputList.size() - 1);
        // 保留助手消息
        inputList.add(assistantMessage);
        // 添加工具失败响应
        var toolResponseMessage = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(tool.id(), tool.name(),
                        "FAILURE: arguments is not valid JSON — the output was truncated because it was too long. "
                                + "Please shorten the content and regenerate a complete JSON output.")))
                .build();
        inputList.add(toolResponseMessage);
        // 添加重试指令：明确要求精简（只说"重新输出完整 JSON"会让模型原样重试、再次被截断）
        inputList.add(new UserMessage("你上一次的输出因内容过长被截断（JSON 不完整、无法解析）。"
                + "请精简后重新输出：done 的 text 只保留结论要点与关键数据，次要细节一律省略，"
                + "不要把大段原文粘进参数，确保 JSON 完整闭合。"));
    }

    private void agentOutput(ReActInput reActInput, List<Message> inputList, AssistantMessage assistantMessage) {
        var status = reActInput.getStatus();
        // DeepSeek 等模型可能省略 current_state 但仍给出 action：
        // 不能因此丢弃整轮动作，否则 Planner 会空转直到步数耗尽
        if (status == null) {
            if (CollUtil.isEmpty(reActInput.getAction())) {
                log.warn("current_state 为空且 action 缺失，可能模型未生成有效状态");
                inputList.add(new UserMessage("你的输出缺少有效的 current_state 字段，请重新输出包含完整思考状态的 JSON"));
                return;
            }
            log.warn("current_state 为空但 action 存在，按 action 继续执行");
            status = new ReActInput.Status();
            status.setEvaluationPreviousGoal("Unknown - 模型未返回 current_state");
            status.setThinking("模型未返回 current_state，已按 action 继续执行");
            status.setMemory("");
            reActInput.setStatus(status);
        }
        log.info("🏹 previous goal:{}", status.getEvaluationPreviousGoal());
        log.info("💾 memory:{}", status.getMemory());
        log.info("🧠 thinking:{}", status.getThinking());

        // 向客户端推送结构化思考过程（type=thinking，agent/step 区分来源；文本不再带 [Agent名] 前缀，前缀移入 agent 字段）
        this.messageSession.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_THINKING)
                .agent(this.name())
                .step(this.currentStep)
                .text(status.getThinking())
                .build());

        // 获取动作列表
        var srcActionList = reActInput.getAction();
        // 如果 action 为空或 null，反馈错误并返回
        if (CollUtil.isEmpty(srcActionList)) {
            log.warn("action 为空，可能模型未生成有效动作");
            inputList.add(new UserMessage("你的输出缺少有效的 action 列表，请确保包含至少一个动作"));
            return;
        }
        log.info("🛠 action:{}", reActInput.getAction());

        var processActionList = new LinkedList<Map<String, Object>>();
        var resultBuilder = new StringBuilder();

        // 1. 展开 action map：模型可能把多个工具塞进同一个 map，
        //    只取第一个 key 会静默丢弃其余工具（如 searchKnowledgeBase）
        var flatActions = new ArrayList<Map<String, Object>>();
        for (var action : srcActionList) {
            if (action == null || action.isEmpty()) {
                continue;
            }
            if (action.size() == 1) {
                // 保留原 map 的 toString（生产环境为 JSONObject），单 key 历史格式与改动前一致
                flatActions.add(action);
                continue;
            }
            log.warn("同一 action map 包含多个工具，将全部执行: {}", action.keySet());
            for (var entry : action.entrySet()) {
                var single = JSONUtil.createObj();
                single.set(entry.getKey(), entry.getValue());
                flatActions.add(single);
            }
        }

        for (int i = 0; i < flatActions.size(); i++) {
            var action = flatActions.get(i);
            processActionList.add(action);
            try {
                var actName = action.keySet().stream().findFirst().orElseThrow();
                var actionResult = actionRegistry.get(actName).apply(BeanUtil.beanToMap(action.get(actName)));
                resultBuilder.append(action).append("->").append(actionResult).append("\n");
            } catch (Exception e) {
                log.error("error in running action:{}", action, e);
                resultBuilder.append(action).append("->").append("Exception:")
                        .append(StrUtil.truncateUtf8(e.getMessage(), 32)).append('\n');
                break;
            }
            if (i != flatActions.size() - 1 && this.isStatusSignificantChanged()) {
                break;
            }
        }

        if (processActionList.size() < flatActions.size()) {
            // 如果已经执行的动作数量小于总动作数量，则说明状态发生了显著变化，需要忽略已经执行的动作。
            // 注意：前面的操作会导致上下文发生重大变化，忽略以下操作：
            resultBuilder.append("NOTICE:previous action leads a significant change on context,ignore following action:");
            var ignore = new ArrayList<>(flatActions);
            ignore.removeAll(processActionList);
            ignore.forEach(act -> {
                resultBuilder.append(act);
                resultBuilder.append("\n");
            });
            // 您应该根据最新状态继续操作
            resultBuilder.append("You should continue you step based on the newest status");
        }

        // 2.得到结果
        var actionResult = resultBuilder.toString();
        log.info("📃 obs:{}", actionResult);

        // 3.按当前结果重建消息列表（历史部分）
        // 删除最新的聊天消息（UserMessage）
        inputList.remove(inputList.size() - 1);
        // 把响应加入到输入列表中
        inputList.add(assistantMessage);
        if (assistantMessage.hasToolCalls()) {
            var toolCall = CollUtil.getFirst(assistantMessage.getToolCalls());
            // 添加工具消息响应
            var toolResponseMessage = ToolResponseMessage.builder()


                    .responses(List.of(new ToolResponseMessage.ToolResponse(toolCall.id(), toolCall.name(), "success")))
                    .build();
            inputList.add(toolResponseMessage);
        }
        inputList.add(new UserMessage(String.format("思路'%s'的行动结果如下:\n%s", status.getThinking(), actionResult)));
    }

    /**
     * 结束 Agent 循环：记录最终结果并停止迭代。
     * 由 done 动作等终止型动作调用。
     *
     * @param result 最终结果
     */
    protected void finish(String result) {
        this.finalResult = result;
        this.agentStop = true;
    }

    /**
     * 将流式响应的多个 chunk 聚合成一个完整的 ChatResponse。
     * 流式场景下：文本按分片累积、工具调用参数按 id 合并分片、metadata 取最后一个 chunk。
     *
     * @param chunks 流式响应分片列表
     * @return 聚合后的完整响应
     */
    private ChatResponse mergeStreamingChunks(List<ChatResponse> chunks) {
        if (CollUtil.isEmpty(chunks)) {
            throw new RuntimeException("流式响应为空");
        }

        // 1. 拼接完整文本
        var text = chunks.stream()
                .map(ChatResponse::getResult)
                .filter(Objects::nonNull)
                .map(Generation::getOutput)
                .filter(Objects::nonNull)
                .map(AssistantMessage::getText)
                .filter(StrUtil::isNotBlank)
                .collect(Collectors.joining());

        // 2. 工具调用按 id 合并（流式下 arguments 会跨 chunk 分片）
        var toolCallMap = new LinkedHashMap<String, AssistantMessage.ToolCall>();
        for (var chunk : chunks) {
            var output = chunk.getResult() == null ? null : chunk.getResult().getOutput();
            if (output == null) {
                continue;
            }
            for (var toolCall : output.getToolCalls()) {
                toolCallMap.merge(toolCall.id(), toolCall,
                        (prev, cur) -> new AssistantMessage.ToolCall(prev.id(), prev.type(), prev.name(),
                                prev.arguments() + cur.arguments()));
            }
        }

        // 3. 完整响应：文本 + 合并后的工具调用 + 最后一个 chunk 的元数据（usage/finishReason）
        var assistantMessage = AssistantMessage.builder()
                .content(text)
                .properties(Map.of())
                .toolCalls(new ArrayList<>(toolCallMap.values()))
                .build();
        return ChatResponse.builder()
                .generations(List.of(new Generation(assistantMessage)))
                .metadata(chunks.get(chunks.size() - 1).getMetadata())
                .build();
    }

    protected boolean isStatusSignificantChanged() {
        return false;
    }

    private List<ToolCallback> getToolCallbacks() {
        return List.of(new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return toolDefinition;
            }

            @Override
            public String call(String toolInput) {
                throw new UnsupportedOperationException("toolCalling should controlled by native program.");
            }
        });
    }

    private void buildCurrentParse(List<Message> inputList) {
        inputList.add(new UserMessage(this.getCurrentStatus()));
    }

    /**
     *  获取任务当前的状态数据，使用L2M规则每次放入上下文最末端
     * @return
     */
    protected abstract String getCurrentStatus();

    /**
     * 1.增加SystemMessage
     * 2.增加主任务对应的UserMessage
     * 3.增加One-Shot Example（可选）
     */
    protected abstract void addInitInput(List<Message> inputList, String task);

    /**
     * 初始化action方法绑定，应与构造参数中传入的schema匹配
     */
    protected void initActionMap() {
        actionRegistry.put("done", paramMap -> {
            var result = MapUtil.getStr(paramMap, "text");
            this.done(result);
            return result;
        });
        toolCallbackProvider().forEach(this::mergeByToolCallbackProvider);
    }

    protected List<ToolCallbackProvider> toolCallbackProvider() {
        return List.of();
    }

    /**
     * 将已有Tool的定义并入ReAct的Schema中，例如MCP服务提供的能力
     */
    private void mergeByToolCallbackProvider(ToolCallbackProvider toolCallback) {
        // 读取原始的工具定义
        JSONObject jsonObject = JSONUtil.parseObj(this.toolSchema);
        String expression = "inputSchema.properties.action.items.properties";
        // 读取具体工具的定义
        JSONObject actionEntry = jsonObject.getByPath(expression, JSONObject.class);
        for (ToolCallback tool : toolCallback.getToolCallbacks()) {
            var def = tool.getToolDefinition();
            // 将子类中定义的工具加入到工具定义中
            actionEntry.set(def.name(), JSONUtil.parseObj(def.inputSchema()));
            actionRegistry.put(def.name(), mp -> tool.call(JSONUtil.toJsonStr(mp)));
        }
        // 回写到原始对象中
        jsonObject.putByPath(expression, actionEntry);
        this.toolSchema = jsonObject.toString();
        this.refreshToolDefinition();
    }

    /**
     * 完成动作
     */
    protected void done(String result) {
        this.agentStop = true;
        this.finalResult = result;
    }

    public void resetReActConfig(Consumer<ReActConfig> cons) {
        cons.accept(reActConfig);
    }

    @Override
    public ChatClient chatClient() {
        return this.chatClient;
    }
}
