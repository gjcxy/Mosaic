package com.xtfcg.orchestraresearch.memory.longterm;


import com.xtfcg.orchestraresearch.memory.api.audit.AuditEntry;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.DeleteResult;
import com.xtfcg.orchestraresearch.memory.api.longterm.WriteResult;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceLoadRequest;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceQuery;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import java.util.List;

/** 用户偏好服务：独立于向量记忆，固定注入时按 scope 优先级取值。 */
public interface PreferenceService {

    List<UserPreference> load(PreferenceLoadRequest request);

    List<UserPreference> query(PreferenceQuery query);

    WriteResult apply(MemoryCandidate candidate, AdmissionDecision decision);

    DeleteResult delete(long id, DeleteRequest request);

    List<AuditEntry> audit(long id);
}
