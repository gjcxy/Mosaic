package com.xtfcg.orchestraresearch.agent.review;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 把报告 HTML 转成审核可读文本：去掉样式/脚本噪声，保留标题、列表与表格结构。
 */
public final class HtmlReportTextExtractor {

    private static final Pattern STYLE_SCRIPT = Pattern.compile("(?is)<(style|script)\\b[^>]*>.*?</\\1>");
    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern HEADING = Pattern.compile("(?is)<h([1-6])\\b[^>]*>(.*?)</h\\1>");
    private static final Pattern LI_OPEN = Pattern.compile("(?i)<li\\b[^>]*>");
    private static final Pattern TR_OPEN = Pattern.compile("(?i)<tr\\b[^>]*>");
    private static final Pattern TR_CLOSE = Pattern.compile("(?i)</tr>");
    private static final Pattern TD_OPEN = Pattern.compile("(?i)<t[dh]\\b[^>]*>");
    private static final Pattern TD_CLOSE = Pattern.compile("(?i)</t[dh]>");
    private static final Pattern BR = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern BLOCK_END = Pattern.compile(
            "(?i)</(p|div|section|article|li|ul|ol|table|blockquote|body|html|head)>");
    private static final Pattern TAG = Pattern.compile("(?is)<[^>]+>");
    private static final Pattern SPACES = Pattern.compile("[\\t\\x0B\\f\\r ]+");

    private HtmlReportTextExtractor() {
    }

    public static String extract(String html) {
        if (StrUtil.isBlank(html)) {
            return "";
        }
        var text = STYLE_SCRIPT.matcher(html).replaceAll("\n");
        text = COMMENT.matcher(text).replaceAll("");
        // 标题转 Markdown 前缀，保留层级
        text = HEADING.matcher(text).replaceAll(m ->
                "\n" + "#".repeat(Integer.parseInt(m.group(1))) + " " + m.group(2) + "\n");
        // 列表与表格转成可读结构
        text = LI_OPEN.matcher(text).replaceAll("\n- ");
        text = TR_OPEN.matcher(text).replaceAll("\n| ");
        text = TD_OPEN.matcher(text).replaceAll("");
        text = TD_CLOSE.matcher(text).replaceAll(" | ");
        text = TR_CLOSE.matcher(text).replaceAll("\n");
        text = BR.matcher(text).replaceAll("\n");
        text = BLOCK_END.matcher(text).replaceAll("\n");
        // 剩余标签剥掉后再解实体，避免 &lt; 被当成标签
        text = TAG.matcher(text).replaceAll("");
        text = HtmlUtil.unescape(text);

        List<String> lines = new ArrayList<>();
        for (String rawLine : text.split("\\R", -1)) {
            var line = StrUtil.trim(SPACES.matcher(rawLine).replaceAll(" "));
            if (StrUtil.isNotBlank(line)) {
                lines.add(line);
            }
        }
        return String.join("\n", lines);
    }
}
