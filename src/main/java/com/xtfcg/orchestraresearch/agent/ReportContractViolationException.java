package com.xtfcg.orchestraresearch.agent;

import java.util.List;

/**
 * Writer 落盘前契约校验失败：携带逐条违规项，禁止保存不合规报告。
 */
public class ReportContractViolationException extends RuntimeException {

    private final String agentName;
    private final List<String> problems;

    public ReportContractViolationException(String agentName, List<String> problems) {
        super(agentName + " 报告契约校验失败：" + String.join("；", problems));
        this.agentName = agentName;
        this.problems = List.copyOf(problems);
    }

    public String getAgentName() {
        return agentName;
    }

    public List<String> getProblems() {
        return problems;
    }
}
