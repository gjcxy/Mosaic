package com.xtfcg.orchestraresearch.agent.review;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 弱模型 Writer 的确定性兜底：证据表中「强」但单一/同源/部分交叉验证的行降为「中」，
 * 并同步正文「强信源支持」表述；合法「强」行保持不变。
 * <p>
 * 只做保守降级，不提升证据等级；门禁仍然保留，结构性问题（缺列/缺链接）继续拦截。
 */
@Slf4j
@Component
public class EvidenceTableNormalizer {

    private static final Pattern TABLE = Pattern.compile("<table[^>]*>.*?</table>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ROW = Pattern.compile("<tr[^>]*>.*?</tr>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CELL = Pattern.compile("(<t[dh][^>]*>)(.*?)(</t[dh]>)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SOURCE_SPLIT = Pattern.compile("[、,，/;；\\s]+");
    private static final String DOWNGRADE_NOTE = "单一来源/同源转载，未经交叉核验";

    private final EvidenceTableValidator validator = new EvidenceTableValidator();

    public String normalize(String html) {
        if (StrUtil.isBlank(html)) {
            return html;
        }
        var matcher = TABLE.matcher(html);
        var out = new StringBuffer();
        int downgraded = 0;
        while (matcher.find()) {
            var normalized = normalizeTable(matcher.group());
            downgraded += normalized.downgraded();
            matcher.appendReplacement(out, Matcher.quoteReplacement(normalized.html()));
        }
        matcher.appendTail(out);
        var result = out.toString();
        if (downgraded > 0) {
            log.warn("证据表确定性降级 {} 行（弱模型 Writer），正文强信源表述同步降级", downgraded);
        }
        if (validator.hasStrengthColumn(result) && !validator.hasStrongRow(result)) {
            result = normalizeBodyClaims(result);
        }
        return result;
    }

    private record NormalizedTable(String html, int downgraded) {
    }

    private NormalizedTable normalizeTable(String table) {
        var rows = new ArrayList<String>();
        var rowMatcher = ROW.matcher(table);
        while (rowMatcher.find()) {
            rows.add(rowMatcher.group());
        }
        if (rows.isEmpty()) {
            return new NormalizedTable(table, 0);
        }
        var header = cells(rows.get(0));
        int strengthCol = indexOf(header, "证据强度");
        if (strengthCol < 0) {
            return new NormalizedTable(table, 0);
        }
        int sourceCol = indexOf(header, "来源");
        int crossCol = indexOfAny(header, "交叉", "核验");
        int remarkCol = indexOf(header, "备注");
        int downgraded = 0;
        for (int i = 1; i < rows.size(); i++) {
            var row = rows.get(i);
            var values = cells(row);
            if (!cell(values, strengthCol).contains("强")) {
                continue;
            }
            if (!violatesStrongRule(values, sourceCol, crossCol)) {
                continue;
            }
            var updated = replaceCell(row, strengthCol, "中");
            if (remarkCol >= 0) {
                var updatedValues = cells(updated);
                var remark = cell(updatedValues, remarkCol);
                if (!remark.contains(DOWNGRADE_NOTE)) {
                    updated = replaceCell(updated, remarkCol,
                            remark + (remark.isBlank() ? "" : "；") + DOWNGRADE_NOTE);
                }
            } else {
                updated = replaceCell(updated, strengthCol, "中（" + DOWNGRADE_NOTE + "）");
            }
            rows.set(i, updated);
            downgraded++;
        }
        if (downgraded == 0) {
            return new NormalizedTable(table, 0);
        }
        var rebuild = ROW.matcher(table);
        var out = new StringBuffer();
        int index = 0;
        while (rebuild.find()) {
            rebuild.appendReplacement(out, Matcher.quoteReplacement(rows.get(index++)));
        }
        rebuild.appendTail(out);
        return new NormalizedTable(out.toString(), downgraded);
    }

    private boolean violatesStrongRule(List<String> values, int sourceCol, int crossCol) {
        if (crossCol >= 0) {
            var cross = cell(values, crossCol);
            if (cross.contains("否") || cross.contains("部分") || cross.contains("间接")) {
                return true;
            }
        }
        if (sourceCol >= 0 && sources(cell(values, sourceCol)).size() < 2) {
            return true;
        }
        return values.stream().anyMatch(cell -> cell.contains("单一来源") || cell.contains("同源转载")
                || cell.contains("未交叉核验"));
    }

    private String normalizeBodyClaims(String html) {
        return html
                .replace("具备强信源支持", "具备信源支持（证据等级见证据表）")
                .replace("强信源支持", "信源支持（证据等级见证据表）")
                .replace("强证据支持", "证据支持（证据等级见证据表）");
    }

    private List<String> cells(String row) {
        var result = new ArrayList<String>();
        var matcher = CELL.matcher(row);
        while (matcher.find()) {
            result.add(HtmlUtil.cleanHtmlTag(matcher.group(2)).replace(' ', ' ').trim());
        }
        return result;
    }

    private String replaceCell(String row, int index, String content) {
        var matcher = CELL.matcher(row);
        int current = 0;
        while (matcher.find()) {
            if (current == index) {
                return row.substring(0, matcher.start(2)) + content + row.substring(matcher.end(2));
            }
            current++;
        }
        return row;
    }

    private int indexOf(List<String> header, String keyword) {
        for (int i = 0; i < header.size(); i++) {
            if (header.get(i).contains(keyword)) {
                return i;
            }
        }
        return -1;
    }

    private int indexOfAny(List<String> header, String... keywords) {
        for (String keyword : keywords) {
            int index = indexOf(header, keyword);
            if (index >= 0) {
                return index;
            }
        }
        return -1;
    }

    private String cell(List<String> values, int index) {
        return index >= 0 && index < values.size() ? values.get(index) : "";
    }

    private LinkedHashSet<String> sources(String raw) {
        var result = new LinkedHashSet<String>();
        for (String token : SOURCE_SPLIT.split(StrUtil.nullToEmpty(raw))) {
            var value = token.trim();
            if (value.isEmpty() || value.matches("\\d+") || value.matches("\\d{4}.*")) {
                continue;
            }
            result.add(value.toLowerCase(Locale.ROOT));
        }
        return result;
    }
}
