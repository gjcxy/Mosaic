package com.xtfcg.orchestraresearch.agent.review;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.util.OutputParser;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 从 writerAgent 子任务的 {@code REVISION_ITEMS:} 块或 Reviewer JSON 的
 * {@code revision_items} 字段解析结构化返修项。
 * <p>
 * 缺失或 JSON 损坏时返回空集合，调用方按旧逻辑处理（向后兼容）。
 */
@Slf4j
public final class RevisionItems {

    public static final String MARKER = "REVISION_ITEMS:";
    private static final int MAX_ITEMS = 16;

    private final List<RevisionItem> items;

    private RevisionItems(List<RevisionItem> items) {
        this.items = List.copyOf(items);
    }

    public static RevisionItems parse(String task) {
        var text = StrUtil.nullToEmpty(task);
        int marker = text.indexOf(MARKER);
        if (marker >= 0) {
            var payload = text.substring(marker + MARKER.length());
            int start = payload.indexOf('[');
            int end = payload.lastIndexOf(']');
            if (start >= 0 && end > start) {
                return parseArray(payload.substring(start, end + 1));
            }
        }
        var json = OutputParser.extractJsonObject(text);
        if (json == null) {
            return new RevisionItems(List.of());
        }
        var direct = json.getJSONArray("revision_items");
        if (direct != null) {
            return new RevisionItems(toItems(direct));
        }
        var action = json.getJSONArray("action");
        if (action != null) {
            var merged = new ArrayList<RevisionItem>();
            for (Object value : action) {
                if (value instanceof JSONObject obj) {
                    var items = obj.getJSONArray("revision_items");
                    if (items != null) {
                        merged.addAll(toItems(items));
                    }
                }
            }
            return new RevisionItems(merged);
        }
        return new RevisionItems(List.of());
    }

    private static RevisionItems parseArray(String raw) {
        try {
            return new RevisionItems(toItems(JSONUtil.parseArray(raw)));
        } catch (Exception e) {
            log.warn("REVISION_ITEMS 解析失败，按无结构化返修项处理: {}", e.getMessage());
            return new RevisionItems(List.of());
        }
    }

    private static List<RevisionItem> toItems(JSONArray array) {
        var parsed = new ArrayList<RevisionItem>();
        for (Object value : array) {
            if (parsed.size() >= MAX_ITEMS) {
                break;
            }
            if (!(value instanceof JSONObject obj)) {
                continue;
            }
            var target = StrUtil.nullToEmpty(obj.getStr("target")).trim();
            if (StrUtil.isBlank(target)) {
                continue;
            }
            parsed.add(new RevisionItem(
                    StrUtil.nullToEmpty(obj.getStr("id")),
                    StrUtil.nullToEmpty(obj.getStr("type")).toLowerCase(Locale.ROOT),
                    target,
                    StrUtil.nullToEmpty(obj.getStr("instruction"))));
        }
        return parsed;
    }

    public List<RevisionItem> all() {
        return items;
    }

    public List<RevisionItem> mustKeep() {
        return items.stream().filter(RevisionItem::mustKeep).toList();
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    public boolean requiresEvidenceTable() {
        return mustKeep().stream().anyMatch(item ->
                "evidence_table".equalsIgnoreCase(item.target())
                        || item.instruction().contains("证据强度"));
    }

    public boolean requiresSourceLinks() {
        return mustKeep().stream().anyMatch(item ->
                "source_links".equalsIgnoreCase(item.target()));
    }

    public boolean requiresRequiredSections() {
        return mustKeep().stream().anyMatch(item ->
                "required_sections".equalsIgnoreCase(item.target()));
    }
}
