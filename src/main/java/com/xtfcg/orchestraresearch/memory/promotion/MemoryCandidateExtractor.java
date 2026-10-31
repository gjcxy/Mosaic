package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.TaskState;

import java.util.List;

/**
 * 晋升候选提取：规则提取 + 模型候选，统一补齐服务端字段。
 */
public interface MemoryCandidateExtractor {

    List<MemoryCandidate> extract(TaskOutcome outcome, TaskState taskState, SessionState session);
}
