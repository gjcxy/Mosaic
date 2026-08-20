package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.agent.prompt.PromptManagement;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;

/**
 * 单轮生成型智能体基类
 * <p>
 * 适用于无工具调用的纯生成任务（分析、撰写、审核）：一次 LLM 调用
 * （系统提示词 + 用户任务）直接输出结果，不需要 ReAct 循环。
 * 子类覆盖 {@link #systemPrompt(String)} / {@link #userPrompt(String)} 定制提示词。
 */
@Slf4j
public abstract class GenerationBaseAgent extends BaseAgent {

    // 注入 AiConfig 中定义的 chatClient（绑定 mainAgentModel）
    @Resource(name = "chatClient")
    protected ChatClient chatClient;
    @Resource
    protected PromptManagement promptManagement;

    @Override
    protected String solve(String task) {
        log.info("[{}] 开始执行单轮生成任务", name());
        // 限流 429 自动退避重试（免费模型并发受限，见 LLMCallRetry）
        return LLMCallRetry.executeWithRetry(name(), ctx -> chatClient.prompt()
                .system(this.systemPrompt(task))
                .user(this.userPrompt(task))
                .call()
                .content());
    }

    /**
     * 系统提示词，由子类定制
     */
    protected String systemPrompt(String task) {
        return "";
    }

    /**
     * 用户提示词，由子类定制
     */
    protected String userPrompt(String task) {
        return task;
    }

    @Override
    public ChatClient chatClient() {
        return this.chatClient;
    }
}
