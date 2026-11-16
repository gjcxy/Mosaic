package com.xtfcg.orchestraresearch.constants;

/**
 * 常量
 */
public interface Constant {

    String TASK = "task";
    String AGENT_DATA = "agentData";
    String MAX_ACTIONS = "max_actions";

    /**
     * 提示词常量
     */
    interface Prompts {
        // ==================== Planner Agent（规划智能体） ====================
        String RESEARCH_PLANNER_SYSTEM = "ResearchPlannerSystem";
        String RESEARCH_PLANNER_USER_TASK = "ResearchPlannerUserTask";
        String PLANNING_STATUS_CONTEXT = "PlanningStatusContext";
        String SUB_TASK_EXECUTOR = "SubTaskExecutor";                       // ReAct 类 Agent 的子任务合并模板
        String SUB_TASK_EXECUTOR_GENERATION = "SubTaskExecutorGeneration";  // 生成类 Agent 的子任务合并模板（无 done 指令）

        // ==================== Researcher Agent（研究员/采集智能体） ====================
        String BROWSER_COLLECTOR_SYSTEM = "BrowserCollectorSystem";
        String BROWSER_COLLECTOR_USER_TASK = "BrowserCollectorUserTask";
        String CONTENT_EXTRACTOR = "ContentExtractor";
        String BROWSER_STATUS_CONTEXT = "BrowserStatusContext";

        // ==================== Analyst Agent（分析师智能体） ====================
        String DATA_ANALYST_SYSTEM = "DataAnalystSystem";
        String DATA_ANALYST_USER_TASK = "DataAnalystUserTask";

        // ==================== Writer Agent（作家/报告生成智能体） ====================
        String REPORT_WRITER_SYSTEM = "ReportWriterSystem";
        String REPORT_TABLE_GENERATOR = "ReportTableGenerator";   // 对应原 promptTable / promptVisionExtract（表格导出，暂搁置）
        String REPORT_CHART_GENERATOR = "ReportChartGenerator";   // 对应原 promptChart（图表导出，暂搁置）
        String FINAL_REPORT_GENERATOR = "FinalReportGenerator";   // 对应原 promptHtmlDoc
        // 分章节生成（配置开关 xtfcg.ai.writer.sectioned-enabled）
        String REPORT_WRITER_OUTLINE_SYSTEM = "ReportWriterOutlineSystem";
        String REPORT_WRITER_OUTLINE_USER_TASK = "ReportWriterOutlineUserTask";
        String REPORT_WRITER_SECTION_SYSTEM = "ReportWriterSectionSystem";
        String REPORT_WRITER_SECTION_USER_TASK = "ReportWriterSectionUserTask";
        String REPORT_SHELL = "ReportShell";

        // ==================== Reviewer Agent（审核智能体） ====================
        String QUALITY_REVIEWER = "QualityReviewerPrompt";             // 审核系统 Prompt（5 维度加权协议）
        String QUALITY_REVIEWER_USER_TASK = "QualityReviewerUserTask"; // 审核用户模板（报告内容/机器分注入）
        String MACHINE_EVALUATION = "MachineEvaluationPrompt";             // 机器评估系统 Prompt（三维度量化打分）
        String MACHINE_EVALUATION_USER_TASK = "MachineEvaluationUserTask"; // 机器评估用户模板（任务/报告内容注入）

        // ==================== Memory（记忆模块） ====================
        String MEMORY_CONSOLIDATION = "MemoryConsolidation"; // 短期记忆压缩摘要的系统 Prompt
    }
}
