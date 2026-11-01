package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PreferencePropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(PreferenceProperties.class);
            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getDefaultOwner()).isEmpty();
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.preference.enabled=false",
                        "xtfcg.ai.memory.preference.default-owner=single-user")
                .run(context -> {
                    var props = context.getBean(PreferenceProperties.class);
                    assertThat(props.isEnabled()).isFalse();
                    assertThat(props.getDefaultOwner()).isEqualTo("single-user");
                });
    }
}
