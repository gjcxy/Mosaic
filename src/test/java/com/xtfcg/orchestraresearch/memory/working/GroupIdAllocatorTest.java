package com.xtfcg.orchestraresearch.memory.working;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GroupIdAllocatorTest {

    @Test
    void rootAndSerialIdsAreStable() {
        assertThat(GroupIdAllocator.root()).isEqualTo("root");
        assertThat(GroupIdAllocator.serial(0)).isEqualTo("solo#0");
        assertThat(GroupIdAllocator.serial(7)).isEqualTo("solo#7");
    }

    @Test
    void parallelBatchMembersHaveDistinctIds() {
        var first = GroupIdAllocator.parallel("batch-1", 0);
        var second = GroupIdAllocator.parallel("batch-1", 1);

        assertThat(first).isEqualTo("batch-1#0");
        assertThat(second).isEqualTo("batch-1#1");
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void parallelRejectsBlankBatchIdOrNegativeIndex() {
        assertThatThrownBy(() -> GroupIdAllocator.parallel(" ", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GroupIdAllocator.parallel("batch-1", -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
