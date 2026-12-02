package com.xtfcg.orchestraresearch.agent.review;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 报告硬契约的唯一渲染源：必需章节、别名、证据分级、来源链接与优先级。
 * <p>
 * 提示词通过 {@code {{REPORT_CONTRACT}}} / {@code {{REPORT_SECTION_CONTRACT}}}
 * 占位符在运行时注入，避免在多个提示词文件中重复维护同一套规则。
 */
@Component
public class ReportContract {

    private static final String EVIDENCE_RULE =
            "证据分级：至少两个相互独立、非转载来源才算「强」；单一来源或同源转载只能标「中/弱」"
                    + "并注明「单一来源/未经交叉核验」；证据表必须有独立「证据强度」列。";
    private static final String LINK_RULE =
            "来源链接：声称已补全链接时必须给出可点击 URL，不得只列域名。";
    private static final String PRECEDENCE_RULE =
            "优先级：硬契约 > Reviewer 建议 > Planner 任务 > 风格优化；冲突时以硬契约为准。";

    private final ReportProperties props;

    public ReportContract(ReportProperties props) {
        this.props = Objects.requireNonNull(props, "ReportProperties 不能为空");
    }

    public List<String> requiredSections() {
        return props.getRequiredSections() == null ? List.of() : List.copyOf(props.getRequiredSections());
    }

    public Map<String, List<String>> sectionAliases() {
        return props.getSectionAliases() == null ? Map.of() : Map.copyOf(props.getSectionAliases());
    }

    /** 补入必需章节时的默认 focus；未知章节使用通用提示。 */
    public static String defaultFocus(String section) {
        return switch (section) {
            case "研究背景" -> "说明研究缘起、问题界定、时间与地域范围。";
            case "核心结论" -> "直接回答用户的核心问题，给出可核验的结论摘要。";
            case "关键发现" -> "列出经证据支持的主要发现，并标注证据强度。";
            case "不足与风险" -> "说明证据局限、未核验项与可能的误判风险。";
            case "建议" -> "按人群或场景给出可执行建议，并标注依据。";
            default -> "围绕最终任务补充「" + section + "」章节内容。";
        };
    }

    /** Planning / Reviewer / 大纲提示词使用的完整契约块。 */
    public String renderForPrompt() {
        var sections = String.join("、", requiredSections());
        var sb = new StringBuilder("## 报告硬契约（最高优先级）\n");
        sb.append("- 必需章节：").append(sections).append("。");
        var aliases = sectionAliases();
        if (!aliases.isEmpty()) {
            aliases.forEach((section, values) -> sb.append(section).append(" 可用标题「")
                    .append(String.join("、", values)).append("」替代；"));
        }
        sb.append("任何任务或审核建议不得删除或重命名这些章节；")
                .append("关键发现可拆成多个章节，标题必须以「关键发现」开头。\n");
        sb.append("- ").append(EVIDENCE_RULE).append('\n');
        sb.append("- ").append(LINK_RULE).append('\n');
        sb.append("- ").append(PRECEDENCE_RULE).append('\n');
        return sb.toString();
    }

    /** 章节写作提示词使用的精简契约块（章节结构由大纲负责，不重复注入）。 */
    public String renderForSectionPrompt() {
        return "## 报告硬契约（本章必须遵守）\n"
                + "- " + EVIDENCE_RULE + "\n"
                + "- " + LINK_RULE + "\n"
                + "- " + PRECEDENCE_RULE + "\n";
    }
}
