package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class LongTermMemoryPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(LongTermMemoryProperties.class);
            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getRecallTopK()).isEqualTo(5);
            assertThat(props.getMinScore()).isEqualTo(0.55);
            assertThat(props.getMaxSummaryChars()).isEqualTo(800);
            assertThat(props.getEpisodicRetentionDays()).isEqualTo(180);
            assertThat(props.getAuditRetentionDays()).isEqualTo(365);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.long-term.enabled=false",
                        "xtfcg.ai.memory.long-term.recall-top-k=9",
                        "xtfcg.ai.memory.long-term.episodic-retention-days=30",
                        "xtfcg.ai.memory.long-term.audit-retention-days=90")
                .run(context -> {
                    var props = context.getBean(LongTermMemoryProperties.class);
                    assertThat(props.isEnabled()).isFalse();
                    assertThat(props.getRecallTopK()).isEqualTo(9);
                    assertThat(props.getEpisodicRetentionDays()).isEqualTo(30);
                    assertThat(props.getAuditRetentionDays()).isEqualTo(90);
                });
    }
}
