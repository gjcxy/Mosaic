package com.xtfcg.orchestraresearch.agent.node;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.constants.Constant;
import com.xtfcg.orchestraresearch.message.MessageSession;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * 分析师节点
 * <p>
 * 纯生成任务：对研究员采集的数据进行单轮结构化分析
 * （核心结论/关键发现/数据支撑/不足与建议），不参与工具循环。
 * 分析结果由规划器作为子任务中间结果注入后续子任务上下文。
 */
@Slf4j
public class AnalystNode extends GenerationBaseAgent {

    public AnalystNode(MessageSession messageSession) {
        // 会话传给基类：流式模式下推送生成增量文本
        super(messageSession);
    }

    @Override
    protected String systemPrompt(String task) {
        return this.promptManagement.getPrompt(Constant.Prompts.DATA_ANALYST_SYSTEM);
    }

    @Override
    protected String userPrompt(String task) {
        return StrUtil.format(this.promptManagement.getPrompt(Constant.Prompts.DATA_ANALYST_USER_TASK),
                Map.of(Constant.TASK, task));
    }

    /**
     * 分析输出包含结论、证据表、矩阵与建议，8k 上限实测会被截断；
     * 与 Writer 一致放宽到 16k（max_tokens 是上限，不生成就不计费）。
     */
    @Override
    protected int maxTokens() {
        return 16384;
    }

    /**
     * 分析输出被截断时保留已生成部分：分析结果可被下游部分使用，但必须显式标注未完成。
     */
    @Override
    protected String onTruncated(String partialText) {
        return partialText + "\n\n[输出达到上限，分析未完成]";
    }
}
