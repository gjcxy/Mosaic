package com.xtfcg.orchestraresearch.memory.working;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemoryServiceContractTest {

    @Test
    void noPublicMethodExposesTaskSnapshot() {
        for (Method method : WorkingMemoryService.class.getMethods()) {
            assertThat(method.getReturnType()).isNotEqualTo(TaskSnapshot.class);
            assertThat(method.getGenericReturnType().getTypeName()).doesNotContain("TaskSnapshot");
        }
    }
}
