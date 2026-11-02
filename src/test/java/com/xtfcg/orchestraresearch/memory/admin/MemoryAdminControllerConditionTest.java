package com.xtfcg.orchestraresearch.memory.admin;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class MemoryAdminControllerConditionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(MemoryAdminService.class, () -> mock(MemoryAdminService.class))
            .withBean(MemoryDemoService.class, () -> mock(MemoryDemoService.class))
            .withUserConfiguration(MemoryAdminController.class);

    @Test
    void controllerIsAbsentByDefault() {
        runner.run(context ->
                assertThat(context).doesNotHaveBean(MemoryAdminController.class));
    }

    @Test
    void controllerIsRegisteredWhenEnabled() {
        runner.withPropertyValues("xtfcg.ai.memory.debug-api.enabled=true")
                .run(context ->
                        assertThat(context).hasSingleBean(MemoryAdminController.class));
    }
}
