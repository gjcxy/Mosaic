package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.convert.Convert;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import com.xtfcg.orchestraresearch.agent.Agent;
import com.xtfcg.orchestraresearch.agent.AgentFactory;
import com.xtfcg.orchestraresearch.agent.BaseAgent;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.agent.ReActBaseAgent;
import com.xtfcg.orchestraresearch.agent.TaskCancelledException;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.agent.review.ReportCompletenessChecker;
import com.xtfcg.orchestraresearch.agent.review.RevisionItem;
import com.xtfcg.orchestraresearch.agent.review.RevisionItems;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.llm.gateway.LlmCallContextHolder;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.working.GroupIdAllocator;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import com.xtfcg.orchestraresearch.util.OutputParser;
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
import org.springframework.beans.factory.annotation.Value;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * 任务规划节点
 * <p>
 * 职责：将用户的研究任务拆解为可执行的子任务链。
 * 通过 ReAct 循环每轮规划一个或多个子任务（generateNext 动作，同轮同 groupId 并行采集），
 * 子任务链作为状态注入上下文，直到规划完成输出 done 动作。
 */
@Slf4j
public class PlannerNode extends ReActBaseAgent {

    @Resource
    private PromptManagement promptManagement;
    // 注入绑定计划模型（plan-model）的 ChatClient：规划推理使用专用模型，与子 Agent 的执行模型（agent-model）分离
    @Resource(name = ModelConfig.PLAN_AGENT_CLIENT)
    private ChatClient chatClient;
    // 注入上下文的硬上限（字符），超限截断并打 WARN 日志
    private static final int MAX_CONTEXT_CHARS = 20000;
    // 子任务摘要上限：Planner 每轮可见的单个结果
    private static final int SUMMARY_MAX_CHARS = 1000;
    // 状态行里单个摘要的展示上限
    private static final int STATUS_SUMMARY_CHARS = 200;
    // 存放agent，key：agentName，value：功能描述
    private final Map<String, String> agentInfo = new HashMap<>();
    // 目标任务
    private String targetTask;
    // 线程安全的动态数组，用来存储子任务链
    private final CopyOnWriteArrayList<SubTaskNode> subTaskChain = new CopyOnWriteArrayList<>();
    // 已执行子任务游标：subTaskChain 中 [0, executedIndex) 已执行。
    // 作用 1：解析失败重试轮不会重复执行已完成的子任务（原实现每次对链尾无条件执行）；
    // 作用 2：批执行前先推进游标防重入。
    private int executedIndex = 0;

    // done.success：决定收尾 TaskStatus；未调用 done（如 maxStep 耗尽）默认按失败收尾
    private boolean doneSuccess = false;
    // 收尾完整性检查：已拒绝 done 的次数（只拒绝一次，防止模型反复 done 死循环）
    private int doneCompletenessRejections = 0;

    @Resource
    private FileStorageService fileStorageService;
    @Resource
    private ReportCompletenessChecker completenessChecker;

    // ===== 并行采集配置（字段注入：AgentFactory 手动 new，构造器参数不可用）=====
    @Value("${xtfcg.ai.parallel.enabled:true}")
    private boolean parallelEnabled;
    @Value("${xtfcg.ai.parallel.max-batch:3}")
    private int maxBatch;
    @Value("${xtfcg.ai.executor.core:2}")
    private int executorCore;
    @Value("${xtfcg.ai.executor.max:4}")
    private int executorMax;
    @Value("${xtfcg.ai.executor.queue:8}")
    private int executorQueue;
    // 审核-返修闭环最大返修轮数：只统计审核失败后的 writer 返修，门禁格式返工不占额度
    @Value("${xtfcg.ai.revision.max-rounds:2}")
    private int maxRevisionRounds;
    // 门禁格式返工独立上限：初始失败后最多再重试 maxContractRetries 次
    @Value("${xtfcg.ai.revision.max-contract-retries:2}")
    private int maxContractRetries;
    // 并行采集线程池（懒创建，任务结束随实例关闭）
    private volatile ExecutorService parallelExecutor;

    public PlannerNode(MessageSession messageSession) {
        super(messageSession);
        // 入口 Agent 是用户对话轮次边界：启用 Redis 短期记忆（历史注入 + 本轮保存）。
        // 子 Agent 不启用——它们与入口共用会话对象，写入会把子任务污染进对话历史
        this.setDialogueMemoryEnabled(true);
        // 注册可派发的执行 Agent 列表（规划器只能从该列表中选择执行者）。
        // 排除 PLANNING_AGENT（规划器自身）与 SUPERVISOR_AGENT（未注册，点名会抛异常）
        for (AgentTypeEnum agentType : AgentTypeEnum.values()) {
            if (agentType == AgentTypeEnum.PLANNING_AGENT || agentType == AgentTypeEnum.SUPERVISOR_AGENT) {
                continue;
            }
            this.agentInfo.put(agentType.getAgentName(), agentType.getDesc());
        }
    }

    @Override
    public String reActSolve(String task) {
        this.subTaskChain.clear();
        this.executedIndex = 0;
        this.doneSuccess = false;
        this.doneCompletenessRejections = 0;
        this.targetTask = task;
        try {
            return super.reActSolve(task);
        } finally {
            // 任务结束关闭并行池（prototype 实例随任务丢弃，线程需随任务释放）
            this.shutdownParallelExecutor();
        }
    }

    @Override
    protected boolean isStatusSignificantChanged() {
        // 拆掉"单轮单 action"执行侧闸门：generateNext/done 之间无上下文互斥，
        // 允许模型在同一轮规划多个子任务（并行化采集的前置条件）。
        // 多余的后续动作不再被忽略，action 列表按序全量执行
        return false;
    }

    @Override
    protected String getCurrentStatus() {
        // 执行本轮待处理的子任务（游标推进，同组并行），返回本轮执行的批
        var batch = this.executePendingSubTasks();
        // 本轮执行结果的汇总（并行批拼接批内各节点结果，串行取单节点结果）
        var latestStr = this.latestBatchSummary(batch);

        // 将子任务链中的结果以字符串拼接，拼接格式为：子任务1->子任务2->子任务3
        var chainStr = subTaskChain.stream()
                .map(SubTaskNode::strInStatus)
                .reduce((x,y) -> x + "->" + y)
                .orElse("[Empty]");

        var params = Map.of(
                "stepData", StrUtil.format("{}/{}", super.currentStep, super.reActConfig.getMaxStep()),
                "dateTime", DateUtil.now(),
                "subTaskChain", chainStr,
                "latestResult", latestStr);
        return StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.PLANNING_STATUS_CONTEXT), params);

    }

    /**
     * 执行本轮待处理的子任务（{@link #executedIndex} 游标之后尚未执行的节点）。
     * <p>
     * 分组语义：从链首待执行节点起，取连续且 (round, groupId) 相同的节点为一组——
     * 同组节点数 &gt; 1 时经并行线程池同时执行（单批上限 {@link #maxBatch}）；
     * 组大小 = 1 或无 groupId 的节点走串行（每次仅执行链首一个）。
     * 只有首个分组在本轮执行，其后的节点（模型违规同轮规划的依赖节点）留待下一轮——
     * "先采集后分析"的链路顺序永不被破坏。
     * <p>
     * 执行前先推进游标（防重入）：并行提交与执行期间即使发生异常，节点也不会被二次执行
     * （顺带修复：解析失败重试轮重复执行链尾子任务的旧缺陷）。
     *
     * @return 本轮执行的子任务批（无待执行节点时返回 null）
     */
    protected List<SubTaskNode> executePendingSubTasks() {
        int chainSize = this.subTaskChain.size();
        if (this.executedIndex >= chainSize) {
            return null;
        }
        // 取消守卫：已收到取消请求不再派发新批（循环将在下一轮边界退出收尾）
        if (this.messageSession.isCancelled()) {
            log.info("[{}] 收到取消请求，不再派发待执行子任务", name());
            return null;
        }
        // 计算批大小：链首节点起，连续同 (round, groupId) 的节点并入批（受 maxBatch 上限约束）
        var first = this.subTaskChain.get(this.executedIndex);
        int batchSize = 1;
        if (this.parallelEnabled && StrUtil.isNotBlank(first.getGroupId())) {
            while (batchSize < this.maxBatch
                    && this.executedIndex + batchSize < chainSize
                    && Objects.equals(first.getRound(), this.subTaskChain.get(this.executedIndex + batchSize).getRound())
                    && Objects.equals(first.getGroupId(), this.subTaskChain.get(this.executedIndex + batchSize).getGroupId())) {
                batchSize++;
            }
        }
        var batch = this.subTaskChain.subList(this.executedIndex, this.executedIndex + batchSize);
        // 单写者断言：同一批内每个子任务必须有独立的工作记忆分区 ID
        var distinctPartitions = batch.stream().map(SubTaskNode::getPartitionGroupId).distinct().count();
        if (distinctPartitions != batch.size()) {
            throw new IllegalStateException("partition groupId collision within batch: "
                    + batch.stream().map(SubTaskNode::getPartitionGroupId).toList());
        }
        // 先推进游标再执行：即使批执行异常，节点也不会被再次执行
        this.executedIndex += batchSize;

        if (batchSize > 1) {
            this.pushStatus(StrUtil.format("开始并行采集 {} 个子任务", batchSize));
            var futures = batch.stream()
                    .map(node -> CompletableFuture.runAsync(
                            LlmCallContextHolder.wrap(() -> this.executeNode(node)), this.parallelExecutor()))
                    .toList();
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
            this.pushStatus(StrUtil.format("{} 项子任务采集完成", batchSize));
        } else {
            this.executeNode(batch.get(0));
        }
        // 批执行完成即写入工作记忆：每个子任务回写计划状态与工具结果摘要
        for (var node : batch) {
            this.onMemoryStepCompleted(this.buildPartitionWrite(node));
        }
        return batch;
    }

    /**
     * 执行单个子任务：查找执行 Agent → 重置最大步数 → 合并上下文 → 调用智能体 → 写回结果。
     * 串行与并行路径共用；单节点异常不影响同批其他节点（try-catch 写入失败结果）。
     */
    protected void executeNode(SubTaskNode node) {
        try {
            var agentType = AgentTypeEnum.agentNameOf(node.getAgent());
            if (agentType == null) {
                node.setResult("未知Agent: " + node.getAgent());
                node.setStatus(PlanItemStatus.FAILED);
                return;
            }
            // 查找对应的智能体，修改最大步数为当前任务的最大步数
            Function<MessageSession, Agent> agentFunction = AgentFactory.getAgent(agentType);
            if (ObjectUtil.isEmpty(agentFunction)) {
                node.setResult("Agent未注册: " + node.getAgent());
                node.setStatus(PlanItemStatus.FAILED);
                return;
            }
            var agent = agentFunction.apply(super.messageSession);
            if (agent instanceof ReActBaseAgent base) {
                base.resetReActConfig(c -> c.setMaxStep(node.getMaxStep()));
            }
            // 按目标 Agent 类型切片中间结果，控制注入上下文的体积
            var ctx = this.buildContext(agentType);
            // 将原任务与目标任务合并（生成类 Agent 使用无 done 指令的合并模板）
            String subTaskWithCtx = agent instanceof GenerationBaseAgent
                    ? this.taskMergingGeneration(targetTask, node.getSubTask(), ctx)
                    : this.taskMerging(targetTask, node.getSubTask(), ctx);
            // 调用智能体，获取结果
            String result = agent.solveTask(subTaskWithCtx);
            if (agent instanceof ReActBaseAgent base) {
                // 记录实际消耗步数，供规划器估算后续子任务 maxStep
                node.setResultStep(base.consumedSteps());
            }
            node.setResult(result);
            node.setSummary(this.buildSummary(agentType, result));
            // BaseAgent 已把异常吞成 "[Agent]:message" 字符串，必须按失败标记判定，
            // 否则 Writer/Analyst/Reviewer 的异常结果会被当成 DONE
            if (agent instanceof BaseAgent base && base.isFailed()) {
                node.setStatus(PlanItemStatus.FAILED);
            } else {
                node.setStatus(resultStatus(result));
            }
        } catch (TaskCancelledException e) {
            // 取消信号：子任务被取消不算执行失败（不记 error 日志），标记结果后由规划循环下一轮收尾
            log.info("子任务已取消:{}", node.getSubTask());
            node.setResult("已取消");
            node.setSummary("已取消");
            node.setStatus(PlanItemStatus.CANCELLED);
        } catch (Exception e) {
            log.error("子任务执行失败:{}", node.getSubTask(), e);
            node.setResult("子任务执行失败: " + e.getMessage());
            node.setSummary(node.getResult());
            node.setStatus(PlanItemStatus.FAILED);
        }
    }

    /**
     * 汇总本轮执行结果注入规划上下文：
     * 优先使用节点摘要（Reviewer JSON 已提取 passed/建议），并行批拼接并标注批规模；
     * 串行/单节点取该节点摘要；本轮无执行节点时回退展示链尾节点摘要。
     */
    String latestBatchSummary(List<SubTaskNode> batch) {
        List<SubTaskNode> nodes = batch;
        if (nodes == null || nodes.isEmpty()) {
            nodes = subTaskChain.stream().reduce((x, y) -> y).map(List::of).orElse(null);
            if (nodes == null) {
                return "[Empty]";
            }
        }
        if (nodes.size() == 1) {
            return labeledSummary(nodes.get(0));
        }
        var sb = new StringBuilder();
        for (SubTaskNode node : nodes) {
            sb.append(labeledSummary(node)).append('\n');
        }
        sb.append(StrUtil.format("(共 {} 项并行子任务)", nodes.size()));
        return sb.toString();
    }

    private static String labeledSummary(SubTaskNode node) {
        return "[" + node.getAgent() + "] " + node.getSubTask() + ":\n" + nodeSummary(node);
    }

    private static String nodeSummary(SubTaskNode node) {
        return StrUtil.isNotBlank(node.getSummary()) ? node.getSummary() : StrUtil.nullToEmpty(node.getResult());
    }

    /**
     * 为子任务结果生成 Planner 可见摘要；Reviewer JSON 提取关键字段，其余截断到 1000 字符。
     */
    String buildSummary(AgentTypeEnum agentType, String result) {
        var text = StrUtil.nullToEmpty(result);
        if (StrUtil.isBlank(text)) {
            return "";
        }
        if (agentType == AgentTypeEnum.REVIEWER_AGENT) {
            var reviewSummary = summarizeReview(text);
            if (reviewSummary != null) {
                return reviewSummary;
            }
        }
        return truncateSummary(text);
    }

    /**
     * 从审核 JSON 提取 passed / overall_score / summary / 前 2 条 revision_suggestions；
     * 解析失败返回 null，由调用方回退到文本摘要。
     */
    private static String summarizeReview(String text) {
        var json = OutputParser.extractJsonObject(text);
        if (json == null) {
            return null;
        }
        Boolean passed = null;
        Object score = null;
        String summary = null;
        var suggestions = new ArrayList<String>();

        JSONArray action = json.getJSONArray("action");
        if (action != null) {
            for (Object item : action) {
                if (!(item instanceof JSONObject obj)) {
                    continue;
                }
                var qualityCheck = obj.getJSONObject("quality_check");
                if (qualityCheck != null) {
                    var value = qualityCheck.getBool("passed");
                    if (value != null) {
                        passed = value;
                    }
                    if (qualityCheck.get("overall_score") != null) {
                        score = qualityCheck.get("overall_score");
                    }
                    if (StrUtil.isNotBlank(qualityCheck.getStr("summary"))) {
                        summary = qualityCheck.getStr("summary");
                    }
                }
                var revision = obj.getJSONArray("revision_suggestions");
                if (revision != null) {
                    for (Object suggestion : revision) {
                        if (suggestion != null) {
                            suggestions.add(String.valueOf(suggestion));
                        }
                    }
                }
            }
        }
        // 提示词里的"不通过示例"把 quality_check / revision_suggestions 放在顶层
        if (passed == null) {
            var qualityCheck = json.getJSONObject("quality_check");
            if (qualityCheck != null) {
                passed = qualityCheck.getBool("passed");
                score = qualityCheck.get("overall_score");
                summary = qualityCheck.getStr("summary");
            }
            var revision = json.getJSONArray("revision_suggestions");
            if (revision != null) {
                for (Object suggestion : revision) {
                    if (suggestion != null) {
                        suggestions.add(String.valueOf(suggestion));
                    }
                }
            }
        }
        if (passed == null) {
            return null;
        }

        var sb = new StringBuilder("审核结果: passed=").append(passed);
        if (score != null) {
            sb.append(", score=").append(score);
        }
        if (StrUtil.isNotBlank(summary)) {
            sb.append("; ").append(summary);
        }
        if (!suggestions.isEmpty()) {
            sb.append("; 建议: ").append(String.join("；",
                    suggestions.subList(0, Math.min(2, suggestions.size()))));
        }
        return truncateSummary(sb.toString());
    }

    private static String truncateSummary(String text) {
        var value = StrUtil.nullToEmpty(text);
        if (value.length() <= SUMMARY_MAX_CHARS) {
            return value;
        }
        return StrUtil.subPre(value, SUMMARY_MAX_CHARS)
                + "\n…[摘要截断：原文 " + value.length() + " 字符]";
    }

    /** 向客户端推送进度消息（并行批开始/完成） */
    private void pushStatus(String text) {
        this.messageSession.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_STATUS)
                .agent(this.name())
                .text(text)
                .build());
    }

    /**
     * 并行采集线程池（懒创建）：仅并行批执行时初始化，任务结束随 reActSolve 关闭。
     * 独立于 WebSocketServiceImpl 的无界缓存池，避免任务并发占满共享线程；
     * CallerRunsPolicy 兜底：队列打满时在调用线程内执行，绝不丢任务。
     */
    private ExecutorService parallelExecutor() {
        if (this.parallelExecutor == null) {
            synchronized (this) {
                if (this.parallelExecutor == null) {
                    ThreadFactory threadFactory = new ThreadFactory() {
                        private final AtomicInteger seq = new AtomicInteger(1);

                        @Override
                        public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "planner-parallel-" + seq.getAndIncrement());
                            t.setDaemon(true);
                            return t;
                        }
                    };
                    this.parallelExecutor = new ThreadPoolExecutor(executorCore, executorMax, 60L, TimeUnit.SECONDS,
                            new LinkedBlockingQueue<>(executorQueue), threadFactory, new ThreadPoolExecutor.CallerRunsPolicy());
                }
            }
        }
        return this.parallelExecutor;
    }

    private void shutdownParallelExecutor() {
        ExecutorService executor = this.parallelExecutor;
        if (executor != null) {
            executor.shutdown();
        }
    }

    private String taskMerging(String targetTask, String subTask, String context) {
        String prompt = this.promptManagement.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR);
        var params = Map.of(
                "targetTask", targetTask,
                "subTask", subTask,
                "context", context
        );
        return StrUtil.format(prompt, params);
    }

    /**
     * 面向生成类 Agent（分析师/作家）的子任务合并模板：
     * 与 {@link #taskMerging(String, String, String)} 相同，但不带"使用 done 操作结束"的 ReAct 协议指令
     */
    private String taskMergingGeneration(String targetTask, String subTask, String context) {
        String prompt = this.promptManagement.getPrompt(Constant.Prompts.SUB_TASK_EXECUTOR_GENERATION);
        var params = Map.of(
                "targetTask", targetTask,
                "subTask", subTask,
                "context", context
        );
        return StrUtil.format(prompt, params);
    }

    /**
     * 按目标 Agent 类型切片子任务中间结果，控制注入上下文的体积。
     * <p>
     * 原实现把全部子任务的中间结果全量序列化注入每个子任务：
     * 4 个 Researcher 的完整采集数据（每份数千字）会全部塞给 Analyst、Writer、甚至下一个 Researcher，
     * 上下文随任务链逐轮膨胀，Planner 单次生成时间随之变长。
     * <p>
     * 切片策略（见 {@link #contextLimit(AgentTypeEnum, AgentTypeEnum)}）：
     * 关键链路 researcher→analyst 全量注入；writer 拿 analyst 全量 + researcher 摘要；
     * researcher 只看前序 researcher 摘要（防并行后重复采集）；reviewer 按报告文件 UUID 读全文，仅需 writer 结果。
     * 最终受 {@link #MAX_CONTEXT_CHARS} 硬上限约束，超限截断并打 WARN 日志。
     */
    String buildContext(AgentTypeEnum targetType) {
        var sb = new StringBuilder();
        for (SubTaskNode node : subTaskChain) {
            if (StrUtil.isBlank(node.getResult())) {
                continue; // 未执行节点（未来规划）跳过
            }
            var nodeType = AgentTypeEnum.agentNameOf(node.getAgent());
            if (nodeType == null) {
                continue;
            }
            var limit = contextLimit(targetType, nodeType);
            if (limit < 0) {
                continue; // 该类型节点不注入目标上下文
            }
            var content = limit == 0
                    ? StrUtil.nullToEmpty(node.getResult())
                    : truncateWithMarker(node.getResult(), limit, node.getAgent(), node.getSubTask());
            sb.append('[').append(node.getAgent()).append(']').append(node.getSubTask()).append(":\n")
                    .append(content).append('\n');
            if (sb.length() > MAX_CONTEXT_CHARS) {
                log.warn("注入上下文超硬上限({}字符)，已截断: target={}, node={}/{}",
                        MAX_CONTEXT_CHARS, targetType, node.getAgent(), node.getSubTask());
                var tail = "\n…[上下文达到 " + MAX_CONTEXT_CHARS + " 字符上限："
                        + node.getAgent() + "「" + node.getSubTask() + "」内容被截断，后续子任务不再注入]";
                var cut = StrUtil.subPre(sb.toString(), MAX_CONTEXT_CHARS);
                sb.setLength(0);
                sb.append(cut).append(tail);
                break;
            }
        }
        return sb.toString();
    }

    /**
     * 按字符截断并附加显式标记：下游能知道是谁、被截了多少。
     */
    private static String truncateWithMarker(String content, int maxChars, String agent, String subTask) {
        var text = StrUtil.nullToEmpty(content);
        if (maxChars <= 0 || text.length() <= maxChars) {
            return text;
        }
        return StrUtil.subPre(text, maxChars)
                + "\n…[已省略：" + agent + "「" + subTask + "」超出 " + maxChars
                + " 字符，原文 " + text.length() + " 字符]";
    }

    /**
     * 目标 Agent 类型注入某节点类型的上下文策略：
     * -1 = 不注入；0 = 全量；&gt;0 = 每份截断字符数
     */
    private static int contextLimit(AgentTypeEnum target, AgentTypeEnum node) {
        return switch (target) {
            case RESEARCHER_AGENT -> node == AgentTypeEnum.RESEARCHER_AGENT ? 1200 : -1;
            case ANALYST_AGENT -> node == AgentTypeEnum.RESEARCHER_AGENT ? 0 : -1;
            case WRITER_AGENT -> node == AgentTypeEnum.ANALYST_AGENT ? 0
                    : (node == AgentTypeEnum.RESEARCHER_AGENT ? 600 : -1);
            case REVIEWER_AGENT -> node == AgentTypeEnum.WRITER_AGENT ? 0 : -1;
            default -> -1;
        };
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

        // 记忆栅栏起始标记（列表末尾必须是它，历史追加其后）
        inputList.add(UserMessage.builder()
                .text(MEMORY_FENCE_START)
                .build());
    }


    /**
     *  生成下一个子任务并加入子任务链
     *  <p>
     *  并行化契约（该工具的 schema 由 @Tool 注解生成，运行时覆盖 schemaBaseReAct.json 中的同名定义）：
     *  同一轮规划出的、groupId 相同的子任务会作为一个并行批同时执行（上限见 maxBatch 配置）；
     *  不传 groupId 的子任务串行执行。依赖其他子任务结果的节点必须留到下一轮规划。
     */
    @Tool(description = "规划下一个子任务节点")
    public String generateNext(@ToolParam(description = "agent名称") String agent,
                               @ToolParam(description = "子任务内容") String subTask,
                               @ToolParam(description = "完成任务的最大步数") int maxStep,
                               @ToolParam(description = "并行分组标识（可选）：同一轮规划出的、groupId 相同的子任务并行执行；不填则串行执行", required = false) String groupId) {
        // 待执行队列守卫：之前轮次规划的子任务还未执行完时，拒绝继续追加规划，避免队列积压与误判
        var pendingRejection = checkPendingQueue();
        if (pendingRejection != null) {
            return pendingRejection;
        }
        // 返修/格式返工守卫：审核后的返修受 maxRevisionRounds 限制；
        // 门禁格式返工不占返修额度，但受独立的 maxContractRetries 限制。
        var rejection = checkWriterDispatch(agent);
        if (rejection != null) {
            return rejection;
        }
        var res = subTaskChain.stream()
                .reduce((x,y) -> y) // 获取最后一个元素
                .map(p -> { // 对最后一个任务进行描述，生成了新的子任务
                    if (p.getStatus() == PlanItemStatus.PENDING
                            && StrUtil.isBlank(p.getResult()) && StrUtil.isBlank(p.getSummary())) {
                        return StrUtil.format(
                                "子任务{}尚未执行（本轮待执行队列中，暂无结果）\n成功规划下一个子任务节点:{}",
                                p.getSubTask(), subTask);
                    }
                    var result = "子任务{}的执行结果:\n{}\n基于此结果成功规划下一个子任务节点:{}";
                    return StrUtil.format(result, p.getSubTask(), p.getResult(), subTask);
                })
                // 没有子任务，就生成新的任务
                .orElseGet(() -> StrUtil.format("成功规划下一个子任务节点:{}", subTask));

        // 审核后的返修：系统追加结构化 revision_items，避免 Planner 改写时丢失 must_keep 项
        var nodeSubTask = appendRevisionItems(subTask, agent);

        // 生成新的子任务节点（round=当前规划轮次，与 groupId 共同构成并行批分组键；空串归一为 null 表示串行）
        var batchId = StrUtil.blankToDefault(groupId, null);
        var ordinal = this.subTaskChain.size();
        // 工作记忆分区 ID：批内每个子任务独立，不能复用 batchId
        var partitionGroupId = batchId == null
                ? GroupIdAllocator.serial(ordinal)
                : GroupIdAllocator.parallel(batchId, ordinal);
        SubTaskNode subTaskNode = SubTaskNode.builder()
                .agent(agent)
                .subTask(nodeSubTask)
                .maxStep(maxStep)
                .groupId(batchId)
                .round(this.currentStep)
                .partitionGroupId(partitionGroupId)
                .status(PlanItemStatus.PENDING)
                .ordinal(ordinal)
                .build();
        // 将子任务加入到任务链
        this.subTaskChain.add(subTaskNode);
        this.onMemoryStepStarted(new PartitionStartRequest(partitionGroupId, batchId, ordinal,
                this.currentStep, agent, nodeSubTask));
        // 计划骨架先落 PENDING 项：任务中断/重启后可恢复出完整子任务链
        this.onMemoryStepCompleted(this.buildPlannedWrite(subTaskNode));
        return res;
    }

    /**
     * 待执行队列守卫：存在上一轮（round &lt; currentStep）规划但尚未执行的子任务时，
     * 拒绝继续追加新子任务并明确提示等待，避免模型把队列中的空结果误判为“执行返回空”。
     *
     * @return null 表示允许规划；否则返回给模型的拒绝提示
     */
    String checkPendingQueue() {
        var pending = new ArrayList<String>();
        for (var node : subTaskChain) {
            if (node.getStatus() == PlanItemStatus.PENDING
                    && (node.getRound() == null || node.getRound() < this.currentStep)) {
                pending.add(StrUtil.format("[{}]{}", node.getAgent(),
                        StrUtil.truncateUtf8(StrUtil.nullToEmpty(node.getSubTask()), 60)));
            }
        }
        if (pending.isEmpty()) {
            return null;
        }
        log.warn("[{}] 仍有 {} 个待执行子任务（之前轮次规划），拒绝继续规划", name(), pending.size());
        return StrUtil.format(
                "仍有 {} 个待执行子任务尚未执行（{}）：请等待其执行完成后再规划新的子任务，不要重复规划或假设它们返回空",
                pending.size(), String.join("；", pending));
    }

    /**
     * 返修/格式返工守卫：审核后的返修受 maxRevisionRounds 限制；
     * 门禁格式返工不占返修额度，但有独立的 maxContractRetries 上限。
     *
     * @return null 表示允许派发；否则返回给模型的拒绝提示
     */
    String checkWriterDispatch(String agent) {
        if (!AgentTypeEnum.WRITER_AGENT.getAgentName().equals(agent)) {
            return null;
        }
        int revisionLimit = Math.max(0, this.maxRevisionRounds);
        int contractRetryLimit = Math.max(0, this.maxContractRetries);
        long writerNodes = subTaskChain.stream()
                .filter(n -> AgentTypeEnum.WRITER_AGENT.getAgentName().equals(n.getAgent()))
                .count();
        int maxWriterNodes = (1 + revisionLimit) * (1 + contractRetryLimit);
        if (writerNodes >= maxWriterNodes) {
            log.warn("[{}] writerAgent 派发次数已达安全上限（{} 次），拒绝继续派发", name(), maxWriterNodes);
            return StrUtil.format("writerAgent 派发次数已达安全上限（{} 次）：请直接使用 done 结束任务，并说明未完成原因",
                    maxWriterNodes);
        }
        if (isContractRetryDispatch()) {
            int retries = contractRetriesAttempted();
            if (retries >= contractRetryLimit) {
                log.warn("[{}] 报告契约格式返工已达上限（{} 次），拒绝再次派发 writerAgent",
                        name(), contractRetryLimit);
                return StrUtil.format("报告契约格式返工已达上限（{} 次）：请直接使用 done 结束任务，并在结果中说明违规项",
                        contractRetryLimit);
            }
            return null;
        }
        if (isRevisionDispatch() && revisionCount() >= revisionLimit) {
            log.warn("[{}] 返修次数已达上限（{} 次），拒绝再次派发 writerAgent 返修任务",
                    name(), revisionLimit);
            return StrUtil.format("返修次数已达上限（{} 次）：审核仍不通过也请直接使用 done 结束任务，将最近一次审核结果作为最终交付说明",
                    revisionLimit);
        }
        return null;
    }

    /**
     * 统计审核后的返修次数：reviewer passed=false 之后的首个 writer 算一次；
     * 同一返修内的门禁格式重试不重复计数。
     */
    int revisionCount() {
        int count = 0;
        boolean pendingRevision = false;
        for (var node : subTaskChain) {
            if (AgentTypeEnum.REVIEWER_AGENT.getAgentName().equals(node.getAgent())) {
                pendingRevision = reviewFailed(node);
            } else if (AgentTypeEnum.WRITER_AGENT.getAgentName().equals(node.getAgent()) && pendingRevision) {
                count++;
                pendingRevision = false;
            }
        }
        return count;
    }

    private boolean isRevisionDispatch() {
        if (subTaskChain.isEmpty()) {
            return false;
        }
        var last = subTaskChain.get(subTaskChain.size() - 1);
        return AgentTypeEnum.REVIEWER_AGENT.getAgentName().equals(last.getAgent()) && reviewFailed(last);
    }

    private boolean isContractRetryDispatch() {
        if (subTaskChain.isEmpty()) {
            return false;
        }
        var last = subTaskChain.get(subTaskChain.size() - 1);
        return AgentTypeEnum.WRITER_AGENT.getAgentName().equals(last.getAgent()) && contractFailed(last);
    }

    /**
     * 链尾连续 writer 契约失败后已经尝试过的格式重试次数（不含首次失败），
     * 用于和 maxContractRetries 比较。
     */
    int contractRetriesAttempted() {
        int failures = 0;
        for (int i = subTaskChain.size() - 1; i >= 0; i--) {
            var node = subTaskChain.get(i);
            if (!AgentTypeEnum.WRITER_AGENT.getAgentName().equals(node.getAgent()) || !contractFailed(node)) {
                break;
            }
            failures++;
        }
        return Math.max(0, failures - 1);
    }

    private static boolean reviewFailed(SubTaskNode node) {
        var summary = StrUtil.nullToEmpty(node.getSummary());
        if (summary.contains("审核结果: passed=false")) {
            return true;
        }
        if (summary.contains("审核结果: passed=true")) {
            return false;
        }
        var text = StrUtil.nullToEmpty(node.getResult());
        return text.contains("passed=false") || text.contains("\"passed\":false")
                || text.contains("\"passed\": false");
    }

    private static boolean contractFailed(SubTaskNode node) {
        var text = StrUtil.nullToEmpty(node.getResult()) + " " + StrUtil.nullToEmpty(node.getSummary());
        return text.contains("报告契约校验失败");
    }

    /**
     * 审核后的返修：把 Reviewer 的 revision_items 原样追加到 writer 子任务，
     * 避免 Planner 自由改写导致 must_keep 项丢失；任务已包含该块时不重复追加。
     */
    String appendRevisionItems(String subTask, String agent) {
        if (!AgentTypeEnum.WRITER_AGENT.getAgentName().equals(agent)
                || !isRevisionDispatch()
                || subTask.contains(RevisionItems.MARKER)) {
            return subTask;
        }
        var last = subTaskChain.get(subTaskChain.size() - 1);
        var items = RevisionItems.parse(last.getResult());
        if (items.isEmpty()) {
            return subTask;
        }
        var array = new JSONArray();
        for (RevisionItem item : items.all()) {
            array.add(new JSONObject()
                    .set("id", item.id())
                    .set("type", item.type())
                    .set("target", item.target())
                    .set("instruction", item.instruction()));
        }
        return subTask + "\n\n" + RevisionItems.MARKER + "\n" + array;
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
        // 防呆：本轮若规划了未执行的子任务（如 generateNext 与 done 同轮输出），拒绝结束，
        // 反馈给模型令其等待执行结果后再 done——否则新规划的子任务永远不会执行。
        // （maxStep 耗尽时的强制收尾调用 currentStep 已超出上限，此时直接结束不拦截）
        if (this.executedIndex < this.subTaskChain.size() && this.currentStep <= this.reActConfig.getMaxStep()) {
            log.warn("done 被拒绝：还有 {} 个子任务未执行（链长 {},已执行 {}）",
                    this.subTaskChain.size() - this.executedIndex, this.subTaskChain.size(), this.executedIndex);
            return "规划未完成：本轮规划的子任务尚未执行，请等待其执行结果后再使用 done";
        }
        // 交付物确定性检查：报告截断/缺章时拒绝一次；模型仍坚持结束则按失败收尾
        if (success) {
            var completeness = this.checkReportCompleteness();
            if (completeness != null && !completeness.passed()) {
                if (this.doneCompletenessRejections == 0) {
                    this.doneCompletenessRejections++;
                    return "交付物不完整：" + String.join("；", completeness.problems())
                            + "。请修复后重新 done；若无法修复，请使用 success=false 结束并说明缺失项";
                }
                success = false;
                log.warn("[{}] 交付物仍不完整，按失败收尾：{}", name(), completeness.problems());
            }
        }
        this.doneSuccess = success;
        this.finish(text);
        log.info("🏁 规划完成，success:{}", success);
        return "规划已结束";
    }

    /**
     * 读取最近一次 writer 子任务的报告文件并做完整性检查；无报告/未注入依赖时跳过。
     */
    private ReportCompletenessChecker.Result checkReportCompleteness() {
        if (fileStorageService == null || completenessChecker == null) {
            return null;
        }
        String uuid = null;
        for (int i = this.subTaskChain.size() - 1; i >= 0; i--) {
            var node = this.subTaskChain.get(i);
            if (AgentTypeEnum.WRITER_AGENT.getAgentName().equals(node.getAgent())) {
                uuid = ReviewerNode.extractUuid(node.getResult());
                if (uuid != null) {
                    break;
                }
            }
        }
        if (uuid == null) {
            return null;
        }
        var bytes = fileStorageService.getFileBytes(uuid);
        if (bytes == null) {
            return new ReportCompletenessChecker.Result(false, List.of("报告文件不存在：" + uuid));
        }
        return completenessChecker.check(new String(bytes, StandardCharsets.UTF_8));
    }

    @Override
    protected TaskStatus taskStatus() {
        return doneSuccess ? TaskStatus.SUCCEEDED : TaskStatus.FAILED;
    }

    @Override
    protected void initActionMap() {
        super.initActionMap();
        // 接线带守卫的 done(Map)：base 的 done(String) 不知道子任务链，会让未执行节点被跳过
        this.actionRegistry.put("done", params -> this.done(params));
    }

    private static PlanItemStatus resultStatus(String result) {
        if ("已取消".equals(result)) {
            return PlanItemStatus.CANCELLED;
        }
        if (StrUtil.isBlank(result) || result.startsWith("未知Agent")
                || result.startsWith("Agent未注册") || result.startsWith("子任务执行失败")) {
            return PlanItemStatus.FAILED;
        }
        return PlanItemStatus.DONE;
    }

    private PartitionWrite buildPlannedWrite(SubTaskNode node) {
        if (this.taskMemorySession == null || node == null) {
            return null;
        }
        var item = TaskState.PlanItem.builder()
                .id(node.getPartitionGroupId())
                .agent(node.getAgent())
                .description(node.getSubTask())
                .status(PlanItemStatus.PENDING)
                .round(node.getRound() == null ? 0 : node.getRound())
                .ordinal(node.getOrdinal())
                .maxStep(node.getMaxStep())
                .groupId(node.getPartitionGroupId())
                .build();
        return PartitionWrite.builder()
                .writeId(java.util.UUID.randomUUID().toString())
                .taskId(this.taskMemorySession.getTaskId())
                .groupId(node.getPartitionGroupId())
                .seq(2L)
                .partial(PartialTaskState.builder().planUpsert(List.of(item)).build())
                .observedAt(System.currentTimeMillis())
                .build();
    }

    private PartitionWrite buildPartitionWrite(SubTaskNode node) {
        if (this.taskMemorySession == null || node == null) {
            return null;
        }
        var now = System.currentTimeMillis();
        var status = node.getStatus() == null ? PlanItemStatus.PENDING : node.getStatus();
        var summary = StrUtil.truncateUtf8(StrUtil.nullToEmpty(node.getResult()), 500);
        var item = TaskState.PlanItem.builder()
                .id(node.getPartitionGroupId())
                .agent(node.getAgent())
                .description(node.getSubTask())
                .status(status)
                .round(node.getRound() == null ? 0 : node.getRound())
                .ordinal(node.getOrdinal())
                .maxStep(node.getMaxStep())
                .groupId(node.getPartitionGroupId())
                .build();
        var tool = TaskState.ToolResultRef.builder()
                .stepId(node.getPartitionGroupId())
                .tool(node.getAgent())
                .status(status == PlanItemStatus.DONE ? "SUCCESS" : status.name())
                .summary(summary)
                .observedAt(now)
                .build();
        return PartitionWrite.builder()
                .writeId(java.util.UUID.randomUUID().toString())
                .taskId(this.taskMemorySession.getTaskId())
                .groupId(node.getPartitionGroupId())
                .seq(3L)
                .partial(PartialTaskState.builder()
                        .planUpsert(List.of(item))
                        .toolResultsAdd(List.of(tool))
                        .rollingSummary(summary)
                        .build())
                .observedAt(now)
                .build();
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
        // Planner 状态/最新结果使用的压缩摘要（避免 20/400 字节截断丢关键信息）
        private String summary;
        private int resultStep = -1;
        // 并行分组标识：同轮规划出的同 groupId 节点作为一个并行批执行；null 表示串行
        private String groupId;
        // 工作记忆分区标识：每个子任务独立（batchId#序号 或 solo#序号），保证单写者
        private String partitionGroupId;
        // 规划轮次：generateNext 执行时的规划器步数，与 groupId 共同构成并行批分组键
        private Integer round;
        // 任务内派发序号：与 round 一起参与合并排序
        private int ordinal;
        // 子任务执行状态：供工作记忆计划项与恢复视图使用
        private PlanItemStatus status = PlanItemStatus.PENDING;

        public String strInStatus() {
            if (status == PlanItemStatus.PENDING
                    && StrUtil.isBlank(summary) && StrUtil.isBlank(result)) {
                return StrUtil.format("[{},Task:{},Status:PENDING,Result:待执行（尚未执行）]",
                        agent, subTask);
            }
            var value = StrUtil.isNotBlank(summary) ? summary : StrUtil.nullToEmpty(result);
            var display = value.length() <= STATUS_SUMMARY_CHARS ? value
                    : StrUtil.subPre(value, STATUS_SUMMARY_CHARS) + "…[已截断]";
            return StrUtil.format("[{},Task:{},Status:{},Result:{},resultStep:{}]",
                    agent,
                    subTask,
                    status == null ? PlanItemStatus.PENDING : status,
                    display,
                    resultStep);
        }
    }

    @Override
    public ChatClient chatClient() {
        return this.chatClient;
    }
}
