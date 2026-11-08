package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SessionWindowReducerTest {

    private static SessionState.RecentMessage msg(String text) {
        return SessionState.RecentMessage.builder()
                .role(MessageRole.USER).text(text).at(1L).build();
    }

    @Test
    void keepsAllWhenUnderWindow() {
        var result = SessionWindowReducer.reduce(
                new SessionWindowInput(List.of(msg("a")), List.of(msg("b")), 20));

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
        assertThat(result.evictedMessages()).isEmpty();
    }

    @Test
    void evictsOldestInOrderWhenOverWindow() {
        var result = SessionWindowReducer.reduce(
                new SessionWindowInput(List.of(msg("a"), msg("b")),
                        List.of(msg("c"), msg("d")), 2));

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("c", "d");
        assertThat(result.evictedMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
    }

    @Test
    void skipsNullAndBlankMessages() {
        var result = SessionWindowReducer.reduce(new SessionWindowInput(null,
                Arrays.asList(null, msg(" "), msg("有效")), 20));

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("有效");
    }

    @Test
    void windowSizeIsAtLeastOne() {
        var result = SessionWindowReducer.reduce(
                new SessionWindowInput(List.of(msg("a"), msg("b")), List.of(msg("c")), 0));

        assertThat(result.recentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("c");
        assertThat(result.evictedMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
    }
}
