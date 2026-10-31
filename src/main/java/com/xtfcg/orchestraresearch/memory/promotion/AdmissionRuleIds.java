package com.xtfcg.orchestraresearch.memory.promotion;

import java.util.List;

/**
 * 准入规则 ID：顺序固定，与设计稿 §6.5 一致。
 */
public final class AdmissionRuleIds {

    public static final String EVIDENCE_REQUIRED = "EVIDENCE_REQUIRED";
    public static final String KEY_REQUIRED = "KEY_REQUIRED";
    public static final String SOURCE_TRUST = "SOURCE_TRUST";
    public static final String PREFERENCE_CONSENT = "PREFERENCE_CONSENT";
    public static final String CONFIDENCE_THRESHOLD = "CONFIDENCE_THRESHOLD";
    public static final String NOT_TEMPORARY = "NOT_TEMPORARY";
    public static final String NO_CHITCHAT = "NO_CHITCHAT";
    public static final String SCOPE_ALLOWED = "SCOPE_ALLOWED";

    public static final List<String> ALL = List.of(
            EVIDENCE_REQUIRED,
            KEY_REQUIRED,
            SOURCE_TRUST,
            PREFERENCE_CONSENT,
            CONFIDENCE_THRESHOLD,
            NOT_TEMPORARY,
            NO_CHITCHAT,
            SCOPE_ALLOWED);

    private AdmissionRuleIds() {
    }
}
