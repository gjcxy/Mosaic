package com.xtfcg.orchestraresearch.config;

import com.xtfcg.orchestraresearch.memory.RedisChatMemoryRepository;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiConfig {

    @Value("${xtfcg.ai.memory.max:100}")
    private Integer maxMessages;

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

    @Bean
    public ChatMemory chatMemory(ChatMemoryRepository chatMemoryRepository) {
        // 基于 chatMemoryRepository 对象构建 chatMemory 对象
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(chatMemoryRepository)
                .maxMessages(this.maxMessages) // 最多保存 100 条对话, 如果超出的话，会自动删除最旧的对话
                .build();
    }

    /**
     * 基于Redis的会话记忆，聊天记忆整合到message列表中实现多轮对话
     */
    @Bean
    public Advisor messageChatMemoryAdvisor(ChatMemory chatMemory){
        // 创建基于 chatMemory 的 Advisor 对象
        return MessageChatMemoryAdvisor.builder(chatMemory).build();
    }
}
