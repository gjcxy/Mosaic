package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.api.CleanupReport;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.api.TaskSummary;

public interface SessionMemoryService {

    SessionState load(String conversationId);

    void addTurn(String conversationId, SessionState.RecentMessage... messages);

    SessionState mergeTaskOutcome(String conversationId, TaskSummary summary);

    void clear(String conversationId);

    CleanupReport cleanup();
}
