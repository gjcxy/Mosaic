package com.xtfcg.orchestraresearch.agent.review;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 报告完整性检查配置：{@code xtfcg.ai.report.*}。
 */
@Data
@Component
@ConfigurationProperties(prefix = "xtfcg.ai.report")
public class ReportProperties {

    /** 关闭后完整性检查恒通过（仅用于灰度/回退）。 */
    private boolean enabled = true;

    /** 报告可见文本的最小字符数。 */
    private int minChars = 1000;

    /** 报告必须包含的章节标题（按可见文本匹配）。 */
    private List<String> requiredSections = new ArrayList<>(List.of(
            "研究背景", "核心结论", "关键发现", "不足与风险", "建议"));

    /** 必需章节的标题别名：仅在标题文本中匹配，避免正文里出现“结论”就误判。 */
    private Map<String, List<String>> sectionAliases = new LinkedHashMap<>(Map.of(
            "核心结论", List.of("结论")));
}
