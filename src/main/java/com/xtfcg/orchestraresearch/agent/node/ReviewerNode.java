package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.util.ReUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;
import com.alibaba.cloud.ai.evaluation.AnswerCorrectnessEvaluator;
import com.alibaba.cloud.ai.evaluation.AnswerFaithfulnessEvaluator;
import com.alibaba.cloud.ai.evaluation.AnswerRelevancyEvaluator;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.message.MessageSession;
import com.xtfcg.orchestraresearch.service.FileStorageService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.EvaluationResponse;
import org.springframework.ai.evaluation.Evaluator;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 审核节点
 * <p>
 * 职责：对作家生成的 HTML 研究报告进行质量审核，分两步：
 * 1. 机器评估：使用 spring-ai-alibaba 内置的 LLM-as-a-Judge 评估器
 *    （{@link AnswerRelevancyEvaluator} / {@link AnswerCorrectnessEvaluator} / {@link AnswerFaithfulnessEvaluator}，
 *    judge 使用 pro 模型）给出相关性/正确性/忠实度分数；
 * 2. LLM 结构化审核：基于 QualityReviewerPrompt 协议输出维度分、是否通过与修改建议，机器分作为参考注入。
 * <p>
 * 审核结果由规划器消费：不通过时规划器可派发作家返修子任务，形成审核-返修闭环。
 */
@Slf4j
public class ReviewerNode extends GenerationBaseAgent {

    // 报告文件ID提取：匹配作家节点返回的 "报告文件ID:{uuid}"（fastSimpleUUID，32 位十六进制）
    private static final String REPORT_UUID_PATTERN = "报告文件ID[:：]\\s*([0-9a-fA-F]{32})";

    @Resource
    private FileStorageService fileStorageService;
    // 注入计划模型（pro）：评估器 judge 使用强模型
    @Resource(name = ModelConfig.PLAN_AGENT)
    private ChatModel planModel;
    private final MessageSession messageSession;

    public ReviewerNode(MessageSession messageSession) {
        this.messageSession = messageSession;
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
        var reportText = StrUtil.trim(HtmlUtil.cleanHtmlTag(new String(bytes, StandardCharsets.UTF_8)));

        // 3. 机器评估（LLM-as-a-Judge，judge 使用 pro 模型）
        var machineScores = this.evaluateByBuiltInEvaluators(task, reportText);
        log.info("[{}] 机器评估完成：\n{}", name(), machineScores);
        this.messageSession.sendMessage(StrUtil.format("机器评估完成：{}", machineScores));

        // 4. LLM 结构化审核（机器分作为参考注入）
        return this.reviewByLLM(task, reportText, machineScores);
    }

    /**
     * 使用 spring-ai-alibaba 内置评估器对报告做机器打分。
     * 每个评估器独立容错：单个评估失败不影响整体审核。
     */
    private String evaluateByBuiltInEvaluators(String task, String reportText) {
        // judge 使用 pro 模型（评估比生成更需要强模型）
        var clientBuilder = ChatClient.builder(this.planModel);
        // 数据依据：任务中携带的采集数据与分析结果（faithfulness 的 FACTS 来源）
        var request = new EvaluationRequest(task, List.of(new Document(task)), reportText);

        var sb = new StringBuilder();
        sb.append(formatMachineScore("relevancy", safeEvaluate(new AnswerRelevancyEvaluator(clientBuilder), request)));
        sb.append(formatMachineScore("correctness", safeEvaluate(new AnswerCorrectnessEvaluator(clientBuilder), request)));
        sb.append(formatMachineScore("faithfulness", safeEvaluate(new AnswerFaithfulnessEvaluator(clientBuilder), request)));
        return sb.toString();
    }

    /**
     * 评估器容错执行：LLM 调用失败时返回"未通过"的降级结果，不中断审核流程
     */
    private EvaluationResponse safeEvaluate(Evaluator evaluator, EvaluationRequest request) {
        try {
            return evaluator.evaluate(request);
        } catch (Exception e) {
            log.error("[{}] 评估器 {} 执行失败", name(), evaluator.getClass().getSimpleName(), e);
            return new EvaluationResponse(false, 0f, StrUtil.format("评估执行失败：{}", e.getMessage()), Map.of());
        }
    }

    private static String formatMachineScore(String dimension, EvaluationResponse response) {
        return StrUtil.format("{}: score={}, pass={}, feedback={}\n",
                dimension, response.getScore(), response.isPass(), StrUtil.nullToEmpty(response.getFeedback()));
    }

    /**
     * LLM 结构化审核：QualityReviewerPrompt 协议 + 报告内容 + 机器分参考
     */
    private String reviewByLLM(String task, String reportText, String machineScores) {
        var system = this.promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER);
        var user = StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.QUALITY_REVIEWER_USER_TASK),
                Map.of(
                        Constant.TASK, task,
                        "reportContent", reportText,
                        "machineScores", machineScores));
        return this.chatClient.prompt()
                .system(system)
                .user(user)
                .call()
                .content();
    }

    /**
     * 从任务文本中提取报告文件 ID（匹配 "报告文件ID:{uuid}"）
     *
     * @param text 任务文本（作家节点的返回结果会经规划器合并到子任务上下文中）
     * @return uuid，未找到时返回 null
     */
    static String extractUuid(String text) {
        return ReUtil.getGroup1(REPORT_UUID_PATTERN, StrUtil.nullToEmpty(text));
    }
}
