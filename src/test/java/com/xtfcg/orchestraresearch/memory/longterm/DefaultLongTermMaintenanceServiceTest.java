package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.config.LongTermMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.LongTermMemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class DefaultLongTermMaintenanceServiceTest {

    private LongTermMemoryStore store;
    private LongTermMemoryProperties props;
    private DefaultLongTermMaintenanceService service;

    @BeforeEach
    void setUp() {
        store = mock(LongTermMemoryStore.class);
        props = new LongTermMemoryProperties();
        service = new DefaultLongTermMaintenanceService(store, props);
        when(store.isAvailable()).thenReturn(true);
    }

    @Test
    void cleanupUsesConfiguredRetentionAndReturnsCounts() {
        var cutoffs = new ArrayList<Long>();
        when(store.purgeExpiredEpisodic(anyLong())).thenAnswer(invocation -> {
            cutoffs.add(invocation.getArgument(0));
            return 3;
        });
        when(store.purgeExpiredAudit(anyLong())).thenAnswer(invocation -> {
            cutoffs.add(invocation.getArgument(0));
            return 4;
        });
        var before = System.currentTimeMillis();

        var report = service.cleanup();

        assertThat(report.getRemovedEpisodic()).isEqualTo(3);
        assertThat(report.getRemovedAudit()).isEqualTo(4);
        assertThat(cutoffs).hasSize(2);
        var eighteenDaysMillis = 180L * 24 * 60 * 60 * 1000;
        var threeSixtyFiveDaysMillis = 365L * 24 * 60 * 60 * 1000;
        assertThat(cutoffs.get(0)).isBetween(before - eighteenDaysMillis - 1000,
                System.currentTimeMillis() - eighteenDaysMillis + 1000);
        assertThat(cutoffs.get(1)).isBetween(before - threeSixtyFiveDaysMillis - 1000,
                System.currentTimeMillis() - threeSixtyFiveDaysMillis + 1000);
    }

    @Test
    void nonPositiveRetentionSkipsAndUnavailableReturnsZero() {
        props.setEpisodicRetentionDays(0);
        props.setAuditRetentionDays(-1);

        var report = service.cleanup();

        assertThat(report.getRemovedEpisodic()).isZero();
        assertThat(report.getRemovedAudit()).isZero();
        verify(store, never()).purgeExpiredEpisodic(anyLong());
        verify(store, never()).purgeExpiredAudit(anyLong());

        when(store.isAvailable()).thenReturn(false);
        assertThat(service.cleanup().getRemovedEpisodic()).isZero();
    }

    @Test
    void storeFailureReturnsPartialCounts() {
        when(store.purgeExpiredEpisodic(anyLong())).thenReturn(2);
        when(store.purgeExpiredAudit(anyLong())).thenThrow(new RuntimeException("db down"));

        var report = service.cleanup();

        assertThat(report.getRemovedEpisodic()).isEqualTo(2);
        assertThat(report.getRemovedAudit()).isZero();
    }
}
