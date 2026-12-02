package com.xtfcg.orchestraresearch.agent.review;

import cn.hutool.core.util.StrUtil;
import cn.hutool.http.HtmlUtil;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 证据强度表确定性校验：要求分级时必须有独立「证据强度」列；
 * 「强」行不得是单一/同源来源，也不得在交叉验证列写“否/部分/间接”。
 */
@Component
public class EvidenceTableValidator {

    private static final Pattern TABLE = Pattern.compile("<table.*?</table>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ROW = Pattern.compile("<tr.*?</tr>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CELL = Pattern.compile("<t[dh][^>]*>(.*?)</t[dh]>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SOURCE_SPLIT = Pattern.compile("[、,，/;；\\s]+");

    public List<String> validate(String html, boolean required) {
        var problems = new ArrayList<String>();
        boolean foundStrengthColumn = false;
        for (var table : all(html, TABLE)) {
            var rows = rows(table);
            if (rows.isEmpty()) {
                continue;
            }
            int strengthCol = indexOf(rows.get(0), "证据强度");
            if (strengthCol < 0) {
                continue;
            }
            foundStrengthColumn = true;
            int sourceCol = indexOf(rows.get(0), "来源");
            int crossCol = indexOfAny(rows.get(0), "交叉", "核验");
            for (int r = 1; r < rows.size(); r++) {
                var cells = rows.get(r);
                var strength = cell(cells, strengthCol);
                if (!strength.contains("强")) {
                    continue;
                }
                if (crossCol >= 0) {
                    var cross = cell(cells, crossCol);
                    if (cross.contains("否") || cross.contains("部分") || cross.contains("间接")) {
                        problems.add("证据强度表第 " + (r + 1) + " 行标「强」但交叉验证为「" + cross + "」");
                    }
                }
                if (sourceCol >= 0) {
                    var sources = sources(cell(cells, sourceCol));
                    if (sources.size() < 2) {
                        problems.add("证据强度表第 " + (r + 1) + " 行标「强」但来源不足两个独立信源");
                    }
                }
                if (cells.stream().anyMatch(c -> c.contains("单一来源") || c.contains("同源转载")
                        || c.contains("未交叉核验"))) {
                    problems.add("证据强度表第 " + (r + 1) + " 行标「强」但行内自述单一来源或同源转载");
                }
            }
        }
        if (required && !foundStrengthColumn) {
            problems.add("任务要求保留证据强度分级，但报告中缺少独立「证据强度」列");
        }
        return problems;
    }

    public boolean hasStrengthColumn(String html) {
        return all(html, TABLE).stream().map(this::rows).filter(r -> !r.isEmpty())
                .anyMatch(rows -> indexOf(rows.get(0), "证据强度") >= 0);
    }

    /**
     * 报告中是否存在任一「强」证据行；用于检查正文“具备强信源支持”与表格定级是否一致。
     */
    public boolean hasStrongRow(String html) {
        for (var table : all(html, TABLE)) {
            var rows = rows(table);
            if (rows.isEmpty()) {
                continue;
            }
            int strengthCol = indexOf(rows.get(0), "证据强度");
            if (strengthCol < 0) {
                continue;
            }
            for (int r = 1; r < rows.size(); r++) {
                if (cell(rows.get(r), strengthCol).contains("强")) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<String> all(String html, Pattern pattern) {
        var result = new ArrayList<String>();
        var matcher = pattern.matcher(StrUtil.nullToEmpty(html));
        while (matcher.find()) {
            result.add(matcher.group());
        }
        return result;
    }

    private List<List<String>> rows(String table) {
        var rows = new ArrayList<List<String>>();
        var rowMatcher = ROW.matcher(table);
        while (rowMatcher.find()) {
            var cells = new ArrayList<String>();
            var cellMatcher = CELL.matcher(rowMatcher.group());
            while (cellMatcher.find()) {
                cells.add(HtmlUtil.cleanHtmlTag(cellMatcher.group(1)).replace(' ', ' ').trim());
            }
            if (!cells.isEmpty()) {
                rows.add(cells);
            }
        }
        return rows;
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

    private String cell(List<String> cells, int index) {
        return index >= 0 && index < cells.size() ? cells.get(index) : "";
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
