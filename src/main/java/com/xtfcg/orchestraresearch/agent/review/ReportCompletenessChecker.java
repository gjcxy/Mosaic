package com.xtfcg.orchestraresearch.agent.review;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 报告完整性确定性检查：HTML 是否闭合、必需章节是否齐全、长度是否达标。
 */
@Component
public class ReportCompletenessChecker {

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
            if (StrUtil.isNotBlank(section) && !text.contains(section)) {
                problems.add("缺少章节：" + section);
            }
        }
        return new Result(problems.isEmpty(), List.copyOf(problems));
    }

    public record Result(boolean passed, List<String> problems) {
    }
}
