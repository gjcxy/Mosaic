package com.xtfcg.orchestraresearch.memory.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MemoryConfig {

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.working")
    public WorkingMemoryProperties workingMemoryProperties() {
        return new WorkingMemoryProperties();
    }

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.session")
    public SessionMemoryProperties sessionMemoryProperties() {
        return new SessionMemoryProperties();
    }

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.promotion")
    public PromotionProperties promotionProperties() {
        return new PromotionProperties();
    }

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.long-term")
    public LongTermMemoryProperties longTermMemoryProperties() {
        return new LongTermMemoryProperties();
    }

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.preference")
    public PreferenceProperties preferenceProperties() {
        return new PreferenceProperties();
    }

    @Bean
    @ConfigurationProperties(prefix = "xtfcg.ai.memory.context")
    public ContextProperties contextProperties() {
        return new ContextProperties();
    }
}
