package com.xtfcg.orchestraresearch.config;

import com.xtfcg.orchestraresearch.memory.ConsolidatingChatMemory;
import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.RedisChatMemoryRepository;
import com.xtfcg.orchestraresearch.memory.ResearchMemoryService;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiConfig {

    @Value("${xtfcg.ai.memory.max-tokens:6000}")
    private Integer maxTokens;
    @Value("${xtfcg.ai.memory.keep-tokens:2000}")
    private Integer keepTokens;
    @Value("${xtfcg.ai.memory.min-summary-tokens:500}")
    private Integer minSummaryTokens;
    @Value("${xtfcg.ai.memory.consolidate-enabled:true}")
    private boolean consolidateEnabled;

    /**
     * 主对话客户端：显式绑定主 Agent 模型（mainAgentModel），
     * 容器中存在多个 ChatModel（mainAgentModel / planModel），必须按名注入避免歧义
     */
    @Bean
    public ChatClient chatClient(@Qualifier(ModelConfig.MAIN_AGENT) ChatModel mainAgentModel,
                                 Advisor loggerAdvisor) {
        return ChatClient.builder(mainAgentModel)
                .defaultAdvisors(loggerAdvisor)
                .build();
    }

    /**
     * 计划器对话客户端：显式绑定计划模型（planModel），供规划类 Agent（如 PlannerNode）使用
     */
    @Bean(name = ModelConfig.PLAN_AGENT_CLIENT)
    public ChatClient planChatClient(@Qualifier(ModelConfig.PLAN_AGENT) ChatModel planModel,
                                     Advisor loggerAdvisor) {
        return ChatClient.builder(planModel)
                .defaultAdvisors(loggerAdvisor)
                .build();
    }

    /**
     * 日志记录器
     */
    @Bean
    public Advisor loggerAdvisor() {
        return new SimpleLoggerAdvisor();
    }

    @Bean
    public ChatMemoryRepository chatMemoryRepository() {
        return new RedisChatMemoryRepository();
    }

    /**
     * 会话记忆（短期）：预算制压缩记忆。
     * 按 token 估算控制预算，超预算把最旧一段摘要压缩（见 ConsolidatingChatMemory），
     * 被摘要的消息同步沉淀长期研究记忆。对外接口仍是 ChatMemory，调用方（Agent）无感。
     */
    @Bean
    public ChatMemory chatMemory(ChatMemoryRepository chatMemoryRepository,
                                 MemorySummarizer memorySummarizer,
                                 ResearchMemoryService researchMemoryService) {
        var memory = new ConsolidatingChatMemory(chatMemoryRepository, memorySummarizer, researchMemoryService);
        memory.setMaxTokens(maxTokens);
        memory.setKeepTokens(keepTokens);
        memory.setMinSummaryTokens(minSummaryTokens);
        memory.setConsolidateEnabled(consolidateEnabled);
        return memory;
    }

}
