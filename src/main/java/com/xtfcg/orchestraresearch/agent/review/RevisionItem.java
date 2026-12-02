package com.xtfcg.orchestraresearch.agent.review;

/**
 * 结构化返修项：type = must_keep（不得回退）或 must_change（必须修改）。
 * target 由 Reviewer 约定，如 evidence_table / required_sections / source_links / content。
 */
public record RevisionItem(String id, String type, String target, String instruction) {

    public boolean mustKeep() {
        return "must_keep".equalsIgnoreCase(type);
    }
}
