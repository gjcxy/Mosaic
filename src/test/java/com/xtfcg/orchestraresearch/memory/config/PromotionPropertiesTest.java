package com.xtfcg.orchestraresearch.memory.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PromotionPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(MemoryConfig.class);

    @Test
    void bindsDefaults() {
        runner.run(context -> {
            var props = context.getBean(PromotionProperties.class);
            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getSemanticMinConfidence()).isEqualTo(0.8);
            assertThat(props.getEpisodicMinConfidence()).isEqualTo(0.6);
            assertThat(props.getPreferenceMinConfidence()).isEqualTo(0.9);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "xtfcg.ai.memory.promotion.enabled=false",
                        "xtfcg.ai.memory.promotion.semantic-min-confidence=0.7",
                        "xtfcg.ai.memory.promotion.preference-min-confidence=0.95")
                .run(context -> {
                    var props = context.getBean(PromotionProperties.class);
                    assertThat(props.isEnabled()).isFalse();
                    assertThat(props.getSemanticMinConfidence()).isEqualTo(0.7);
                    assertThat(props.getPreferenceMinConfidence()).isEqualTo(0.95);
                });
    }
}
