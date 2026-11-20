package com.xtfcg.orchestraresearch.tool;

import cn.hutool.core.util.StrUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 网络搜索 query 规则：关键词上限、超长拆分、媒体名与主题词分离。
 */
final class SearchQueryRules {

    static final int MAX_KEYWORDS = 8;
    static final int MAX_SUB_QUERIES = 3;

    /**
     * 常见媒体名：与主题词混在一起会稀释检索意图，统一剥离；需要限定媒体时由提示词引导用 site: 语法。
     */
    private static final Set<String> MEDIA_TERMS = Set.of(
            "36氪", "量子位", "机器之心", "虎嗅", "钛媒体", "澎湃", "澎湃新闻",
            "财新", "财新网", "第一财经", "界面", "界面新闻", "新浪科技", "腾讯科技",
            "网易科技", "凤凰网科技", "少数派", "知乎", "微博", "微信公众号",
            "新京报", "南方周末", "新华社", "人民网", "央视新闻", "央视网", "新华网",
            "中国新闻网", "科技日报", "财联社", "每日经济新闻", "经济观察报",
            "21世纪经济报道", "华尔街见闻", "金融时报", "纽约时报", "华盛顿邮报",
            "麻省理工科技评论", "路透社", "彭博", "彭博社", "techcrunch", "infoq");

    private SearchQueryRules() {
    }

    /**
     * 原始 query → 实际发给搜索引擎的 query 列表；空 query 返回空列表。
     */
    static List<String> effectiveQueries(String rawQuery) {
        var tokens = tokens(rawQuery);
        if (tokens.isEmpty()) {
            return List.of();
        }
        var topic = tokens.stream().filter(token -> !isMediaTerm(token)).toList();
        // 全是媒体名时无法再拆主题，保留原 query，避免搜出空结果
        return split(topic.isEmpty() ? tokens : topic);
    }

    private static boolean isMediaTerm(String token) {
        var cleaned = token.replaceAll("^[\\p{Punct}，。、；：！？（）【】《》]+|[\\p{Punct}，。、；：！？（）【】《》]+$", "");
        return MEDIA_TERMS.contains(cleaned.toLowerCase(Locale.ROOT));
    }

    private static List<String> tokens(String rawQuery) {
        if (StrUtil.isBlank(rawQuery)) {
            return List.of();
        }
        return Arrays.asList(rawQuery.trim().split("\\s+"));
    }

    /**
     * 均衡拆分：9-16 词拆 2 条，17-24 词拆 3 条；最多 3 条，超长时不丢词。
     */
    private static List<String> split(List<String> tokens) {
        var size = tokens.size();
        if (size <= MAX_KEYWORDS) {
            return List.of(String.join(" ", tokens));
        }
        var count = Math.min(MAX_SUB_QUERIES, (size + MAX_KEYWORDS - 1) / MAX_KEYWORDS);
        var chunk = (size + count - 1) / count;
        var queries = new ArrayList<String>();
        for (int from = 0; from < size; from += chunk) {
            queries.add(String.join(" ", tokens.subList(from, Math.min(size, from + chunk))));
        }
        return queries;
    }
}
