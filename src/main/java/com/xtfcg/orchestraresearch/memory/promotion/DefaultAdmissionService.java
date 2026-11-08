package com.xtfcg.orchestraresearch.memory.promotion;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 默认准入裁决：8 条规则全部执行，全部通过才接受。
 */
@Service
public class DefaultAdmissionService implements AdmissionService {

    private final PromotionProperties props;

    public DefaultAdmissionService(PromotionProperties props) {
        this.props = props;
    }

    @Override
    public AdmissionDecision evaluate(MemoryCandidate candidate, SessionState session) {
        if (candidate == null) {
            return AdmissionDecision.builder()
                    .accepted(false)
                    .outcome(AdmissionOutcome.REJECT)
                    .ruleResults(List.of())
                    .reason("候选为空")
                    .decidedAt(System.currentTimeMillis())
                    .build();
        }
        var safeSession = session == null ? new SessionState() : session;
        var results = List.of(
                evidenceRequired(candidate),
                keyRequired(candidate),
                sourceTrust(candidate),
                preferenceConsent(candidate),
                confidenceThreshold(candidate),
                notTemporary(candidate),
                noChitchat(candidate),
                scopeAllowed(candidate, safeSession));

        var accepted = results.stream().allMatch(AdmissionDecision.RuleResult::isPassed);
        var reason = accepted ? "全部规则通过" : results.stream()
                .filter(rule -> !rule.isPassed())
                .map(rule -> rule.getRuleId() + ": " + rule.getReason())
                .collect(Collectors.joining("；"));
        return AdmissionDecision.builder()
                .candidateId(candidate.getCandidateId())
                .accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .ruleResults(results)
                .reason(reason)
                .decidedAt(System.currentTimeMillis())
                .build();
    }

    private static AdmissionDecision.RuleResult evidenceRequired(MemoryCandidate candidate) {
        var hasEvidence = candidate.getEvidence() != null && candidate.getEvidence().stream()
                .anyMatch(evidence -> evidence != null && StrUtil.isNotBlank(evidence.getRef()));
        return hasEvidence
                ? pass(AdmissionRuleIds.EVIDENCE_REQUIRED, "存在有效证据引用")
                : fail(AdmissionRuleIds.EVIDENCE_REQUIRED, "缺少有效证据引用");
    }

    private static AdmissionDecision.RuleResult keyRequired(MemoryCandidate candidate) {
        if (candidate.getType() == null) {
            return fail(AdmissionRuleIds.KEY_REQUIRED, "记忆类型为空");
        }
        return switch (candidate.getType()) {
            case SEMANTIC, PREFERENCE -> StrUtil.isNotBlank(candidate.getMemoryKey())
                    ? pass(AdmissionRuleIds.KEY_REQUIRED, "memoryKey 存在")
                    : fail(AdmissionRuleIds.KEY_REQUIRED, "语义/偏好候选缺少 memoryKey");
            case EPISODIC -> StrUtil.isNotBlank(candidate.getOriginTaskId())
                    ? pass(AdmissionRuleIds.KEY_REQUIRED, "originTaskId 存在")
                    : fail(AdmissionRuleIds.KEY_REQUIRED, "情景候选缺少 originTaskId");
        };
    }

    private static AdmissionDecision.RuleResult sourceTrust(MemoryCandidate candidate) {
        if (candidate.getSource() == null) {
            return fail(AdmissionRuleIds.SOURCE_TRUST, "来源为空");
        }
        var allowed = switch (candidate.getSource()) {
            case USER_EXPLICIT, USER_CONFIRMED, VERIFIED_TOOL, REPORT_ARTIFACT -> true;
            case MODEL_INFERENCE, CHITCHAT, LEGACY -> false;
        };
        return allowed
                ? pass(AdmissionRuleIds.SOURCE_TRUST, "来源可信")
                : fail(AdmissionRuleIds.SOURCE_TRUST, "来源不可信: " + candidate.getSource());
    }

    private static AdmissionDecision.RuleResult preferenceConsent(MemoryCandidate candidate) {
        if (candidate.getType() != MemoryType.PREFERENCE) {
            return pass(AdmissionRuleIds.PREFERENCE_CONSENT, "非偏好候选");
        }
        return candidate.getSource() == MemorySource.USER_EXPLICIT
                ? pass(AdmissionRuleIds.PREFERENCE_CONSENT, "用户明确表达")
                : fail(AdmissionRuleIds.PREFERENCE_CONSENT, "偏好只接受 USER_EXPLICIT");
    }

    private AdmissionDecision.RuleResult confidenceThreshold(MemoryCandidate candidate) {
        if (candidate.getType() == null) {
            return fail(AdmissionRuleIds.CONFIDENCE_THRESHOLD, "记忆类型为空");
        }
        var min = switch (candidate.getType()) {
            case SEMANTIC -> props.getSemanticMinConfidence();
            case EPISODIC -> props.getEpisodicMinConfidence();
            case PREFERENCE -> props.getPreferenceMinConfidence();
        };
        var confidence = candidate.getConfidence();
        if (Double.isNaN(confidence) || confidence < 0 || confidence > 1) {
            return fail(AdmissionRuleIds.CONFIDENCE_THRESHOLD, "置信度越界: " + confidence);
        }
        return confidence >= min
                ? pass(AdmissionRuleIds.CONFIDENCE_THRESHOLD, "置信度达标")
                : fail(AdmissionRuleIds.CONFIDENCE_THRESHOLD,
                        "置信度 " + confidence + " 低于阈值 " + min);
    }

    private static AdmissionDecision.RuleResult notTemporary(MemoryCandidate candidate) {
        return candidate.isTemporary()
                ? fail(AdmissionRuleIds.NOT_TEMPORARY, "临时/一次性内容不晋升")
                : pass(AdmissionRuleIds.NOT_TEMPORARY, "非临时内容");
    }

    private static AdmissionDecision.RuleResult noChitchat(MemoryCandidate candidate) {
        if (candidate.getSource() == MemorySource.CHITCHAT) {
            return fail(AdmissionRuleIds.NO_CHITCHAT, "寒暄内容不晋升");
        }
        if (StrUtil.isBlank(candidate.getValue()) && StrUtil.isBlank(candidate.getSummary())) {
            return fail(AdmissionRuleIds.NO_CHITCHAT, "无信息量内容");
        }
        return pass(AdmissionRuleIds.NO_CHITCHAT, "有信息量");
    }

    private static AdmissionDecision.RuleResult scopeAllowed(MemoryCandidate candidate, SessionState session) {
        if (candidate.getScope() == null) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "作用域为空");
        }
        if (candidate.getType() == null) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "记忆类型为空");
        }
        return switch (candidate.getScope()) {
            case PROJECT -> fail(AdmissionRuleIds.SCOPE_ALLOWED, "PROJECT 作用域暂未支持");
            case CONVERSATION -> conversationScope(candidate, session);
            case GLOBAL -> globalScope(candidate);
        };
    }

    private static AdmissionDecision.RuleResult conversationScope(MemoryCandidate candidate,
                                                                   SessionState session) {
        if (StrUtil.isBlank(candidate.getOwnerKey())) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "会话作用域缺少 ownerKey");
        }
        if (StrUtil.isNotBlank(session.getConversationId())
                && !session.getConversationId().equals(candidate.getOwnerKey())) {
            return fail(AdmissionRuleIds.SCOPE_ALLOWED, "ownerKey 与当前会话不一致");
        }
        return pass(AdmissionRuleIds.SCOPE_ALLOWED, "会话作用域合法");
    }

    private static AdmissionDecision.RuleResult globalScope(MemoryCandidate candidate) {
        if (candidate.getType() == MemoryType.PREFERENCE) {
            return candidate.getSource() == MemorySource.USER_EXPLICIT
                    ? pass(AdmissionRuleIds.SCOPE_ALLOWED, "用户明确偏好可全局生效")
                    : fail(AdmissionRuleIds.SCOPE_ALLOWED, "全局偏好只接受 USER_EXPLICIT");
        }
        var rank = candidate.getSource() == null ? 0 : candidate.getSource().rank();
        return rank >= MemorySource.VERIFIED_TOOL.rank()
                ? pass(AdmissionRuleIds.SCOPE_ALLOWED, "证据等级允许全局")
                : fail(AdmissionRuleIds.SCOPE_ALLOWED, "证据等级不足，不能提升到全局");
    }

    private static AdmissionDecision.RuleResult pass(String ruleId, String reason) {
        return AdmissionDecision.RuleResult.builder()
                .ruleId(ruleId).passed(true).reason(reason).build();
    }

    private static AdmissionDecision.RuleResult fail(String ruleId, String reason) {
        return AdmissionDecision.RuleResult.builder()
                .ruleId(ruleId).passed(false).reason(reason).build();
    }
}
