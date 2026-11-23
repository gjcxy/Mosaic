package com.xtfcg.orchestraresearch.tool;

import cn.hutool.core.util.StrUtil;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 网络搜索覆盖度守卫：记录已接受的搜索方向，拒绝与历史 query 覆盖度 >= 阈值的重复搜索。
 * 每个 Researcher 实例一个，避免并行子任务共享状态。
 */
public class SearchCoverageGuard {

    public static final double DEFAULT_THRESHOLD = 0.8;

    private final double threshold;
    private final List<Covered> covered = new ArrayList<>();
    private int consecutiveRejections;

    public SearchCoverageGuard() {
        this(DEFAULT_THRESHOLD);
    }

    SearchCoverageGuard(double threshold) {
        if (threshold <= 0 || threshold > 1) {
            throw new IllegalArgumentException("threshold must be in (0, 1]: " + threshold);
        }
        this.threshold = threshold;
    }

    /**
     * 检查并记录 query：放行时记入覆盖集；重复时返回命中信息且不记录。
     */
    public Optional<Rejection> check(String rawQuery) {
        var effectiveQueries = SearchQueryRules.effectiveQueries(rawQuery);
        if (effectiveQueries.isEmpty()) {
            return Optional.empty();
        }
        var best = findBestMatch(effectiveQueries);
        if (best != null && best.similarity() >= threshold) {
            consecutiveRejections++;
            return Optional.of(new Rejection(rawQuery, best.matchedQuery(), best.similarity()));
        }
        for (var effective : effectiveQueries) {
            covered.add(new Covered(rawQuery, features(effective)));
        }
        consecutiveRejections = 0;
        return Optional.empty();
    }

    public List<String> coveredQueries() {
        return covered.stream().map(Covered::rawQuery).distinct().toList();
    }

    public int consecutiveRejections() {
        return consecutiveRejections;
    }

    private Match findBestMatch(List<String> effectiveQueries) {
        Match best = null;
        for (var effective : effectiveQueries) {
            var features = features(effective);
            for (var history : covered) {
                var similarity = similarity(features, history.features());
                if (best == null || similarity > best.similarity()) {
                    best = new Match(history.rawQuery(), similarity);
                }
            }
        }
        return best;
    }

    private static double similarity(Features left, Features right) {
        return Math.max(jaccard(left.keywords(), right.keywords()),
                jaccard(left.bigrams(), right.bigrams()));
    }

    private static double jaccard(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        var intersection = new HashSet<>(left);
        intersection.retainAll(right);
        var union = new HashSet<>(left);
        union.addAll(right);
        return (double) intersection.size() / union.size();
    }

    private static Features features(String query) {
        var normalized = normalize(query);
        if (normalized.isEmpty()) {
            return new Features(Set.of(), Set.of());
        }
        var keywords = new HashSet<String>();
        for (var token : normalized.split(" ")) {
            if (!token.isEmpty()) {
                keywords.add(token);
            }
        }
        var compact = normalized.replace(" ", "");
        var bigrams = new HashSet<String>();
        for (int i = 0; i + 1 < compact.length(); i++) {
            bigrams.add(compact.substring(i, i + 2));
        }
        return new Features(keywords, bigrams);
    }

    private static String normalize(String query) {
        if (StrUtil.isBlank(query)) {
            return "";
        }
        return query.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .trim()
                .replaceAll("\\s+", " ");
    }

    public record Rejection(String query, String matchedQuery, double similarity) {
    }

    private record Covered(String rawQuery, Features features) {
    }

    private record Features(Set<String> keywords, Set<String> bigrams) {
    }

    private record Match(String matchedQuery, double similarity) {
    }
}
