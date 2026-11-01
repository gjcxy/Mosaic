package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class ContextPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(ContextProperties.class);
            assertThat(props.getTokenBudget()).isEqualTo(6000);
            assertThat(props.getPreferenceMaxItems()).isEqualTo(30);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.context.token-budget=3000",
                        "xtfcg.ai.memory.context.preference-max-items=5")
                .run(context -> {
                    var props = context.getBean(ContextProperties.class);
                    assertThat(props.getTokenBudget()).isEqualTo(3000);
                    assertThat(props.getPreferenceMaxItems()).isEqualTo(5);
                });
    }
}
