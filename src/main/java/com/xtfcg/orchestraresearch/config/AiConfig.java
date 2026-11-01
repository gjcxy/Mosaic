package com.xtfcg.orchestraresearch.config;

import com.xtfcg.orchestraresearch.llm.LlmProvider;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiConfig {

    /**
     * 主对话客户端：显式绑定主 Agent 模型（mainAgentModel），
     * 容器中存在多个 ChatModel（mainAgentModel / planModel），必须按名注入避免歧义
     */
    @Bean
    public ChatClient chatClient(LlmProvider llmProvider, Advisor loggerAdvisor) {
        return ChatClient.builder(llmProvider.mainAgentModel())
                .defaultAdvisors(loggerAdvisor)
                .build();
    }

    /**
     * 计划器对话客户端：显式绑定计划模型（planModel），供规划类 Agent（如 PlannerNode）使用
     */
    @Bean(name = ModelConfig.PLAN_AGENT_CLIENT)
    public ChatClient planChatClient(LlmProvider llmProvider, Advisor loggerAdvisor) {
        return ChatClient.builder(llmProvider.planModel())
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

}
