package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.agent.node.AnalystNode;
import com.xtfcg.orchestraresearch.agent.node.PlannerNode;
import com.xtfcg.orchestraresearch.agent.node.ResearcherNode;
import com.xtfcg.orchestraresearch.agent.node.ReviewerNode;
import com.xtfcg.orchestraresearch.agent.node.WriterNode;
import com.xtfcg.orchestraresearch.enums.AgentTypeEnum;
import com.xtfcg.orchestraresearch.message.MessageSession;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Agent 工厂：按类型注册 Agent 的创建函数，Agent 均为 prototype 作用域。
 */
@SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection")
@Configuration
public class AgentFactory {

    public static final Map<AgentTypeEnum, Function<MessageSession, Agent>> AGENT_FUNC_MAP = new HashMap<>();

    /**
     * 初始化方法，完成Agent的注册
     */

    @PostConstruct
    public void init() {
        // 注册任务规划智能体
        AGENT_FUNC_MAP.put(AgentTypeEnum.PLANNING_AGENT, this::planningAgent);
        // 注册研究员智能体
        AGENT_FUNC_MAP.put(AgentTypeEnum.RESEARCHER_AGENT, this::ResearcherAgent);
        // 注册分析师智能体
        AGENT_FUNC_MAP.put(AgentTypeEnum.ANALYST_AGENT, this::AnalystAgent);
        // 注册作家智能体
        AGENT_FUNC_MAP.put(AgentTypeEnum.WRITER_AGENT, this::WriterAgent);
        // 注册审核智能体
        AGENT_FUNC_MAP.put(AgentTypeEnum.REVIEWER_AGENT, this::ReviewerAgent);
    }

    @Bean
    @Scope(value = ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public Agent WriterAgent(MessageSession messageSession) {
        return new WriterNode(messageSession);
    }

    @Bean
    @Scope(value = ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public Agent ReviewerAgent(MessageSession messageSession) {
        return new ReviewerNode(messageSession);
    }

    @Bean
    @Scope(value = ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public Agent AnalystAgent(MessageSession messageSession) {
        return new AnalystNode(messageSession);
    }

    @Bean
    @Scope(value = ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public Agent ResearcherAgent(MessageSession messageSession) {
        return new ResearcherNode(messageSession);
    }

    /**
     * 根据agentTypeEnum获取对应的Agent
     */
    public static Function<MessageSession, Agent> getAgent(AgentTypeEnum agentTypeEnum) {
        Function<MessageSession, Agent> fun = AGENT_FUNC_MAP.get(agentTypeEnum);
        if (null == fun) {
            throw new IllegalArgumentException("找不到对应的智能体: " + agentTypeEnum);
        }
        return fun;
    }

    /**
     * 任务规划智能体，交由Spring管理
     *
     * @param messageSession 会话对象
     * @return 查找到的智能体实例
     */
    @Bean
    @Scope(value = ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    public Agent planningAgent(MessageSession messageSession) {
        return new PlannerNode(messageSession);
    }
}
