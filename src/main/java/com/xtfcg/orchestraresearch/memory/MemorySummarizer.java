package com.xtfcg.orchestraresearch.memory;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.agent.LLMCallRetry;
import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import com.xtfcg.orchestraresearch.config.ModelConfig;
import com.xtfcg.orchestraresearch.constants.Constant;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 对话摘要器：把一段即将被短期记忆淘汰的旧对话压成一条摘要（供
 * {@link ConsolidatingChatMemory} 压缩预算、同步沉淀长期研究记忆）。
 * <p>
 * 走计划模型（plan-model，强模型）——摘要是判断类任务（保留什么、丢什么）。
 * 三道守卫，任一不满足返回 null（调用方据此保留原消息）：
 * 入参为空 / 模型输出为空 / 摘要没有变短（≥ 原文，压缩无意义且会浪费预算）。
 */
@Slf4j
@Component
public class MemorySummarizer {

    // 摘要输出上限：摘要比其他生成任务短得多，收紧上限即可
    private static final int MAX_TOKENS = 2048;

    @Resource
    private PromptManagement promptManagement;
    // 计划模型客户端（plan-model，强模型）：与 ReviewerNode 同一 Bean（ModelConfig.PLAN_AGENT_CLIENT）
    @Resource(name = ModelConfig.PLAN_AGENT_CLIENT)
    private ChatClient chatClient;

    /**
     * 把一段对话压成摘要
     *
     * @param messages 待摘要的消息（按时间顺序）
     * @return 摘要文本；无法安全压缩（空/没变短/调用失败）时返回 null
     */
    public String summarize(List<Message> messages) {
        if (CollUtil.isEmpty(messages)) {
            return null;
        }
        try {
            var sb = new StringBuilder();
            for (Message message : messages) {
                if (StrUtil.isNotBlank(message.getText())) {
                    sb.append(message.getText()).append('\n');
                }
            }
            var source = sb.toString();
            if (StrUtil.isBlank(source)) {
                return null;
            }
            var prompt = promptManagement.getPrompt(Constant.Prompts.MEMORY_CONSOLIDATION);
            // 429 限流自动退避重试（与全项目 LLM 调用同一闸门）
            var raw = LLMCallRetry.executeWithRetry("MemorySummarizer", ctx -> this.chatClient.prompt()
                    .system(prompt)
                    .user(source)
                    // 显式设输出上限：不设会落到服务端默认值（GLM 默认 4096），长摘要被隐性截断
                    .options(DeepSeekChatOptions.builder().maxTokens(MAX_TOKENS).build())
                    .call()
                    .content());
            var summary = StrUtil.trim(raw);
            if (StrUtil.isBlank(summary)) {
                log.warn("摘要模型返回空内容，保留原消息");
                return null;
            }
            if (TokenEstimator.estimate(summary) >= TokenEstimator.estimate(source)) {
                // 模型没真正压缩（原样吐回或更啰嗦）：压了也没意义，还会白丢原文
                log.warn("摘要未变短（原文 {} token，摘要 {} token），保留原消息",
                        TokenEstimator.estimate(source), TokenEstimator.estimate(summary));
                return null;
            }
            return summary;
        } catch (Exception e) {
            // 摘要失败不阻断记忆写入：调用方保留原消息
            log.warn("对话摘要失败（保留原消息）: {}", e.getMessage());
            return null;
        }
    }
}
