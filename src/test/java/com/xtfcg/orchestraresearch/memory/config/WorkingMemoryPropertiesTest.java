package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class WorkingMemoryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(WorkingMemoryProperties.class);
            assertThat(props.getPartitionTtlHours()).isEqualTo(24);
            assertThat(props.getMaxPartitions()).isEqualTo(50);
            assertThat(props.getMaxToolResults()).isEqualTo(20);
            assertThat(props.getMaxFacts()).isEqualTo(100);
            assertThat(props.getMaxEntities()).isEqualTo(50);
            assertThat(props.getSummaryMaxChars()).isEqualTo(2000);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.working.partition-ttl-hours=48",
                        "xtfcg.ai.memory.working.max-entities=7",
                        "xtfcg.ai.memory.working.summary-max-chars=500")
                .run(context -> {
                    var props = context.getBean(WorkingMemoryProperties.class);
                    assertThat(props.getPartitionTtlHours()).isEqualTo(48);
                    assertThat(props.getMaxEntities()).isEqualTo(7);
                    assertThat(props.getSummaryMaxChars()).isEqualTo(500);
                });
    }
}
