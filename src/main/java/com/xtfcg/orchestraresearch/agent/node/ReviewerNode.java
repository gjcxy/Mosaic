package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.agent.CancellableStreamCollector;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.agent.review.HtmlReportTextExtractor;
import com.xtfcg.orchestraresearch.agent.review.ReportCompletenessChecker;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.dto.DialogMessageDTO;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import com.xtfcg.orchestraresearch.util.OutputParser;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * 审核节点
 * <p>
 * 职责：对作家生成的 HTML 研究报告进行质量审核，分两步（两步均走计划模型 plan-model，强模型）：
 * 1. 机器评估：自研 LLM-as-a-Judge 一次调用给出相关性/正确性/忠实度分数，
 *    经 {@link OutputParser} 容错解析（免费模型经常用 Markdown 包裹 JSON，库内置评估器零容错会抛异常）；
 * 2. LLM 结构化审核（静默流式聚合，绕开非流式 180s 硬切）：
 *    基于 QualityReviewerPrompt 协议输出维度分、是否通过与修改建议，机器分作为参考注入。
 * <p>
 * 审核结果由规划器消费：不通过时规划器可派发作家返修子任务，形成审核-返修闭环。
 */
@Slf4j
public class ReviewerNode extends GenerationBaseAgent {

    // 报告文件ID提取：匹配作家节点返回的 "报告文件ID:{uuid}"（fastSimpleUUID，32 位十六进制）
    private static final String REPORT_UUID_PATTERN = "报告文件ID[:：]\\s*([0-9a-fA-F]{32})";
    // 返修复审会显式标注“最新报告文件ID”，优先于上下文中的旧 ID
    private static final String LATEST_REPORT_UUID_PATTERN = "最新报告文件ID[:：]\\s*([0-9a-fA-F]{32})";

    @Resource
    private FileStorageService fileStorageService;
    // 确定性完整性检查：截断/缺章不交给 LLM 判断
    @Resource
    private ReportCompletenessChecker completenessChecker;
    // 计划模型客户端（plan-model，强模型）：机器评估与结构化判定两步审核都走它。
    // 判定产出的 passed 直接决定是否返修（一轮返修 = 一整轮 Writer + Reviewer 的 token 成本），
    // 与评估一样属于"判断"而非"生成"，用弱模型做判定不划算
    @Resource(name = ModelConfig.PLAN_AGENT_CLIENT)
    private ChatClient planChatClient;

    public ReviewerNode(MessageSession messageSession) {
        super(messageSession);
    }

    /**
     * 结构化审核 JSON 含逐项检查与返修建议，长报告在 8k 上限下会被截断；
     * 与 Writer/Analyst 对齐到 16k（max_tokens 是上限，不生成就不计费）。
     */
    @Override
    protected int maxTokens() {
        return 16384;
    }

    @Override
    protected String solve(String task) {
        // 1. 从任务文本中提取报告文件 ID
        var uuid = extractUuid(task);
        if (StrUtil.isBlank(uuid)) {
            log.warn("[{}] 任务中未找到报告文件ID，无法审核", name());
            return "[ReviewerNode] 审核失败：任务中未找到报告文件ID";
        }
        // 2. 读回报告 HTML 并转为纯文本
        byte[] bytes = this.fileStorageService.getFileBytes(uuid);
        if (bytes == null) {
            log.warn("[{}] 报告文件不存在，uuid:{}", name(), uuid);
            return StrUtil.format("[ReviewerNode] 审核失败：报告文件不存在（{}）", uuid);
        }
        var html = new String(bytes, StandardCharsets.UTF_8);
        // 确定性完整性检查：截断/缺章时不调用 LLM，直接把失败结果交回 Planner
        var completeness = this.completenessChecker == null ? null : this.completenessChecker.check(html);
        if (completeness != null && !completeness.passed()) {
            log.warn("[{}] 报告完整性检查未通过：{}", name(), completeness.problems());
            this.messageSession.sendMessage(DialogMessageDTO.builder()
                    .type(DialogMessageDTO.TYPE_STATUS)
                    .agent(this.name())
                    .text(StrUtil.format("完整性检查未通过：{}", String.join("；", completeness.problems())))
                    .build());
            return this.completenessFailure(completeness);
        }
        var reportText = HtmlReportTextExtractor.extract(html);

        // 3. 机器评估（LLM-as-a-Judge，judge 使用 pro 模型）
        var machineScores = this.evaluateByBuiltInEvaluators(task, reportText);
        if (completeness != null) {
            machineScores = machineScores + "完整性检查: 通过\n";
        }
        log.info("[{}] 机器评估完成：\n{}", name(), machineScores);
        this.messageSession.sendMessage(DialogMessageDTO.builder()
                .type(DialogMessageDTO.TYPE_STATUS)
                .agent(this.name())
                .text(StrUtil.format("机器评估完成：{}", machineScores))
                .build());

        // 4. LLM 结构化审核（机器分作为参考注入）
        return this.reviewByLLM(task, reportText, machineScores);
    }

    /**
     * 机器评估（LLM-as-a-Judge，judge 使用 pro 模型）：一次调用输出相关性/正确性/忠实度三维分数。
     * <p>
     * 不使用 spring-ai-alibaba 内置评估器：其 evaluate() 对 judge 输出零容错（直接 readTree），
     * 免费模型（如 GLM-4.7-Flash）经常用 Markdown 包裹 JSON，会抛 JsonParseException。
     * 自研实现配合 {@link OutputParser} 容错解析；整体失败时降级，不中断审核流程。
     */
    private String evaluateByBuiltInEvaluators(String task, String reportText) {
        try {
            var system = this.promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION);
            var user = StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.MACHINE_EVALUATION_USER_TASK),
                    Map.of(Constant.TASK, task, "reportContent", reportText));
            var raw = this.planChatClient.prompt()
                    .system(system)
                    .user(user)
                    // 显式设输出上限（与下方判定调用同一契约）：审核输出一律不落服务端默认值
                    .options(DeepSeekChatOptions.builder().maxTokens(this.maxTokens()).build())
                    .call()
                    .content();

            var json = OutputParser.extractJsonObject(raw);
            if (json == null) {
                throw new RuntimeException("judge 输出无法解析为 JSON，原始内容：" + StrUtil.truncateUtf8(raw, 200));
            }

            var sb = new StringBuilder();
            sb.append(formatMachineScore("relevancy", json));
            sb.append(formatMachineScore("correctness", json));
            sb.append(formatMachineScore("faithfulness", json));
            // feedback 是三个维度共用的一条（提示词只要求模型给一句话），单独打一次，
            // 否则同一句话会挂在三个维度下面各印一遍，看起来像维度串了
            sb.append(StrUtil.format("feedback: {}\n", StrUtil.nullToEmpty(json.getStr("feedback"))));
            return sb.toString();
        } catch (Exception e) {
            log.error("[{}] 机器评估失败", name(), e);
            return StrUtil.format("机器评估失败：{}（已降级，仅以结构化审核为准）\n", e.getMessage());
        }
    }

    private static String formatMachineScore(String dimension, JSONObject json) {
        var score = json.getDouble(dimension, 0d);
        return StrUtil.format("{}: score={}, pass={}\n", dimension, score, score >= 0.5);
    }

    /**
     * LLM 结构化审核：QualityReviewerPrompt 协议 + 报告内容 + 机器分参考。
     * 走计划模型（强模型）——判定的 passed 决定是否返修，是审核链路上代价最高的一次判断。
     */
    private String reviewByLLM(String task, String reportText, String machineScores) {
        var system = this.promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER);
        var user = StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK),
                Map.of(
                        Constant.TASK, task,
                        "reportContent", reportText,
                        "machineScores", machineScores));
        // 非流式请求会被供应商在约 180s 硬切（kimi 长推理必超），改为静默流式聚合：
        // 只累计 content delta，不向客户端推送 chunk；截断/取消语义与生成类 Agent 一致。
        var result = collectReviewStream(
                this.planChatClient.prompt()
                        .system(system)
                        .user(user)
                        // 显式设输出上限：判定 JSON 随报告长度与问题数增长，不设会落到服务端默认 4096，
                        // 截断后 Planner 读不到 quality_check.passed，审核-返修闭环失灵
                        .options(DeepSeekChatOptions.builder().maxTokens(this.maxTokens()).build())
                        .stream()
                        .chatResponse(),
                () -> this.messageSession != null && this.messageSession.isCancelled());
        // 判定 JSON 被 max_tokens 截断：不能把残缺结果返回给 Planner
        if (result.truncated()) {
            return this.onTruncated(result.content());
        }
        return result.content();
    }

    /**
     * 静默收集结构化审核的流式响应：只拼接 content delta，不向客户端推送。
     * 供应商对非流式请求约 180s 硬切，流式按块到达可绕开；取消由收集器轮询处理。
     */
    static ReviewStream collectReviewStream(Flux<ChatResponse> flux, BooleanSupplier cancelled) {
        var content = new StringBuilder();
        var truncated = new AtomicBoolean(false);
        CancellableStreamCollector.consume(flux, chunk -> {
            if (isFinishReasonLength(chunk)) {
                truncated.set(true);
            }
            var generation = chunk == null ? null : chunk.getResult();
            if (generation != null && generation.getOutput() != null) {
                content.append(StrUtil.nullToEmpty(generation.getOutput().getText()));
            }
        }, cancelled);
        return new ReviewStream(content.toString(), truncated.get());
    }

    /**
     * 流式审核聚合结果：content 为判定 JSON 全文，truncated 表示 finish_reason=length。
     */
    record ReviewStream(String content, boolean truncated) {
    }

    /**
     * 完整性检查失败时返回与结构化审核一致的 JSON 契约，供 Planner 进入返修/失败收尾。
     */
    private String completenessFailure(ReportCompletenessChecker.Result completeness) {
        var problems = completeness.problems();
        var summary = "报告完整性检查未通过：" + String.join("；", problems);
        var currentState = JSONUtil.createObj()
                .set("evaluation_previous_goal", "审核不通过，报告不完整")
                .set("memory", summary)
                .set("thinking", "确定性检查发现报告缺失或截断，未调用 LLM 审核");
        var action = new JSONArray();
        action.add(JSONUtil.createObj().set("quality_check", JSONUtil.createObj()
                .set("passed", false)
                .set("overall_score", 0)
                .set("summary", summary)));
        action.add(JSONUtil.createObj().set("revision_suggestions",
                problems.stream().map(p -> "必须修复：" + p).toList()));
        return JSONUtil.createObj()
                .set("current_state", currentState)
                .set("action", action)
                .toString();
    }

    /**
     * 从任务文本中提取报告文件 ID（匹配 "报告文件ID:{uuid}"）
     *
     * @param text 任务文本（作家节点的返回结果会经规划器合并到子任务上下文中）
     * @return uuid，未找到时返回 null
     */
    static String extractUuid(String text) {
        var normalized = StrUtil.nullToEmpty(text);
        var latest = lastGroup1(LATEST_REPORT_UUID_PATTERN, normalized);
        return latest != null ? latest : lastGroup1(REPORT_UUID_PATTERN, normalized);
    }

    /**
     * 取最后一个匹配：返修上下文把旧 ID 放在前、最新任务 ID 放在末尾。
     */
    private static String lastGroup1(String regex, String text) {
        var matcher = Pattern.compile(regex).matcher(text);
        String last = null;
        while (matcher.find()) {
            last = matcher.group(1);
        }
        return last;
    }
}
