package com.xtfcg.orchestraresearch.memory.shortterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.api.SessionState;

import java.util.ArrayList;
import java.util.List;

/**
 * 原文窗口归约：只决定保留哪些消息、淘汰哪些消息，不做摘要。
 */
public final class SessionWindowReducer {

    private SessionWindowReducer() {
    }

    public static WindowResult reduce(List<SessionState.RecentMessage> current,
                                      List<SessionState.RecentMessage> incoming,
                                      int windowSize) {
        var all = new ArrayList<SessionState.RecentMessage>();
        addValid(all, current);
        addValid(all, incoming);

        var size = Math.max(1, windowSize);
        if (all.size() <= size) {
            return new WindowResult(all, List.of());
        }
        var cut = all.size() - size;
        return new WindowResult(new ArrayList<>(all.subList(cut, all.size())),
                new ArrayList<>(all.subList(0, cut)));
    }

    private static void addValid(List<SessionState.RecentMessage> target,
                                 List<SessionState.RecentMessage> source) {
        if (source == null) {
            return;
        }
        for (var message : source) {
            if (message != null && StrUtil.isNotBlank(message.getText())) {
                target.add(message);
            }
        }
    }

    public record WindowResult(List<SessionState.RecentMessage> recentMessages,
                               List<SessionState.RecentMessage> evictedMessages) {
    }
}
