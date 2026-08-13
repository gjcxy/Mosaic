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

        // ==================== Researcher Agent（研究员/采集智能体） ====================
        String BROWSER_COLLECTOR_SYSTEM = "BrowserCollectorSystem";
        String BROWSER_COLLECTOR_USER_TASK = "BrowserCollectorUserTask";
        String CONTENT_EXTRACTOR = "ContentExtractor";
        String BROWSER_STATUS_CONTEXT = "BrowserStatusContext";

        // ==================== Writer Agent（作家/报告生成智能体） ====================
        String REPORT_TABLE_GENERATOR = "ReportTableGenerator";   // 对应原 promptTable / promptVisionExtract
        String REPORT_CHART_GENERATOR = "ReportChartGenerator";   // 对应原 promptChart
        String FINAL_REPORT_GENERATOR = "FinalReportGenerator";   // 对应原 promptHtmlDoc
        String SUB_TASK_EXECUTOR = "SubTaskExecutor";             // 对应原 promptPlanningTaskMerging

        // ==================== Reviewer Agent（审核智能体） ====================
        String QUALITY_REVIEWER = "QualityReviewerPrompt";        // 新设计的审核 Prompt
    }
}
