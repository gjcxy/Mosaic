package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class SessionMemoryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(SessionMemoryProperties.class);
            assertThat(props.getWindowSize()).isEqualTo(20);
            assertThat(props.getTtlHours()).isEqualTo(168);
            assertThat(props.getMaxTaskRefs()).isEqualTo(10);
            assertThat(props.getSummaryMaxChars()).isEqualTo(2000);
            assertThat(props.getOverflowMax()).isEqualTo(40);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.session.window-size=8",
                        "xtfcg.ai.memory.session.ttl-hours=24",
                        "xtfcg.ai.memory.session.overflow-max=5")
                .run(context -> {
                    var props = context.getBean(SessionMemoryProperties.class);
                    assertThat(props.getWindowSize()).isEqualTo(8);
                    assertThat(props.getTtlHours()).isEqualTo(24);
                    assertThat(props.getOverflowMax()).isEqualTo(5);
                });
    }
}
