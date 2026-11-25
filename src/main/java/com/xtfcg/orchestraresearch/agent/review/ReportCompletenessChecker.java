package com.xtfcg.orchestraresearch.agent.review;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 报告完整性确定性检查：HTML 是否闭合、必需章节是否齐全、长度是否达标。
 */
@Component
public class ReportCompletenessChecker {

    private static final Pattern HEADING_PATTERN =
            Pattern.compile("<h[1-6][^>]*>(.*?)</h[1-6]>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final ReportProperties props;

    public ReportCompletenessChecker(ReportProperties props) {
        this.props = props;
    }

    public Result check(String html) {
        if (!props.isEnabled()) {
            return new Result(true, List.of());
        }
        if (StrUtil.isBlank(html)) {
            return new Result(false, List.of("报告内容为空"));
        }

        var problems = new ArrayList<String>();
        var lower = html.toLowerCase(Locale.ROOT);
        if (!lower.contains("<html")) {
            problems.add("缺少 <html> 文档结构");
        }
        if (!lower.contains("</html>")) {
            problems.add("HTML 未闭合（缺少 </html>）");
        }

        var text = HtmlUtil.cleanHtmlTag(html);
        if (text.length() < Math.max(0, props.getMinChars())) {
            problems.add("报告长度不足（< " + props.getMinChars() + " 字符）");
        }
        for (String section : props.getRequiredSections()) {
            if (StrUtil.isNotBlank(section) && !containsSection(html, text, section)) {
                problems.add("缺少章节：" + section);
            }
        }
        return new Result(problems.isEmpty(), List.copyOf(problems));
    }

    /**
     * 精确章节名沿用可见文本匹配；别名只认标题，避免正文里的“结论”蒙混过关。
     */
    private boolean containsSection(String html, String text, String section) {
        if (text.contains(section)) {
            return true;
        }
        var aliases = props.getSectionAliases().getOrDefault(section, List.of());
        if (aliases.isEmpty()) {
            return false;
        }
        var matcher = HEADING_PATTERN.matcher(html);
        while (matcher.find()) {
            var heading = HtmlUtil.cleanHtmlTag(matcher.group(1)).trim();
            for (String alias : aliases) {
                if (StrUtil.isNotBlank(alias) && heading.contains(alias)) {
                    return true;
                }
            }
        }
        return false;
    }

    public record Result(boolean passed, List<String> problems) {
    }
}
