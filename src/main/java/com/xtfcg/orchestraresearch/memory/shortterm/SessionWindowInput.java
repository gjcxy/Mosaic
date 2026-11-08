package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;

import java.util.List;

/** 原文窗口归约输入：已有窗口 + 本轮消息 + 窗口上限。 */
public record SessionWindowInput(List<SessionState.RecentMessage> current,
                                 List<SessionState.RecentMessage> incoming,
                                 int windowSize) {
}
