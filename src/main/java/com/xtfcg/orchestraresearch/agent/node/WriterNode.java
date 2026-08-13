package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.GenerationBaseAgent;
import com.xtfcg.orchestraresearch.message.MessageSession;
import lombok.extern.slf4j.Slf4j;

/**
 * 作家节点
 * <p>
 * 纯生成任务：基于分析结果单轮生成研究报告，不参与工具循环。
 * 提示词由后续实现覆盖 {@link #systemPrompt(String)} / {@link #userPrompt(String)} 定制。
 */
@Slf4j
public class WriterNode extends GenerationBaseAgent {

    public WriterNode(MessageSession messageSession) {
        // 工厂按原型约定传入会话；单轮生成节点暂不消费会话
    }
}
