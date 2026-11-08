package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;

/**
 * 晋升编排：提取候选并逐条裁决；只产出结果，不写长期存储。
 */
public interface PromotionService {

    PromotionResult promote(TaskOutcome outcome, TaskState taskState, SessionState session);
}
