package com.xtfcg.orchestraresearch.enums;

import cn.hutool.core.util.EnumUtil;
import lombok.Getter;

/**
 * 智能体类型
 */
@Getter
public enum AgentTypeEnum {

    /**
     * 规划智能体 - 将研究主题拆解为可执行的子任务列表
     */
    PLANNING_AGENT("planningAgent", "任务规划智能体"),

    /**
     * 监督者智能体 - 任务入口，负责理解用户意图、分发任务、协调子Agent
     */
    SUPERVISOR_AGENT("supervisorAgent", "监督者智能体"),

    /**
     * 研究员智能体 - 执行网络搜索、知识库检索等信息采集工作
     */
    RESEARCHER_AGENT("researcherAgent", "信息采集智能体"),

    /**
     * 分析师智能体 - 对采集到的数据进行分析、提炼洞察和关键发现
     */
    ANALYST_AGENT("analystAgent", "数据分析智能体"),

    /**
     * 作家智能体 - 将分析结果组织成结构化、专业的报告
     */
    WRITER_AGENT("writerAgent", "报告撰写智能体"),

    /**
     * 审核智能体 - 对生成的报告进行质量评估、事实核查和优化建议
     */
    REVIEWER_AGENT("reviewerAgent", "质量审核智能体");

    private final String agentName;
    private final String desc;

    AgentTypeEnum(String agentName, String desc) {
        this.agentName = agentName;
        this.desc = desc;
    }

    @Override
    public String toString() {
        return this.name();
    }


    /**
     * 通过智能体的名称查找枚举
     */
    public static AgentTypeEnum agentNameOf(String agentName) {
        return EnumUtil.getBy(AgentTypeEnum::getAgentName, agentName);
    }
}
