package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.api.shared.CleanupReport;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.shortterm.TaskSummary;

public interface SessionMemoryService {

    SessionState load(String conversationId);

    void addTurn(String conversationId, SessionState.RecentMessage... messages);

    SessionState mergeTaskOutcome(String conversationId, TaskSummary summary);

    void clear(String conversationId);

    CleanupReport cleanup();
}
