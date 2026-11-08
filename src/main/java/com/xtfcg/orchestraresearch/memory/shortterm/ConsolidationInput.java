package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;

import java.util.List;

/** 摘要合并输入：原摘要 + overflow + 本轮淘汰消息。 */
public record ConsolidationInput(String rollingSummary,
                                 List<SessionState.RecentMessage> overflowMessages,
                                 List<SessionState.RecentMessage> evictedMessages) {
}
