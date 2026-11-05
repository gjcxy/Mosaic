package com.xtfcg.orchestraresearch.llm.gateway;

import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class LangfuseTracingConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LangfuseTracingConfig.class);

    @Test
    void createsExporterWhenBothKeysPresent() {
        runner.withPropertyValues(
                "langfuse.public-key=pk-lf-test",
                "langfuse.secret-key=sk-lf-test",
                "langfuse.host=https://langfuse.example.com"
        ).run(ctx -> assertThat(ctx).hasSingleBean(OtlpHttpSpanExporter.class));
    }

    @Test
    void skipsExporterWhenKeysMissing() {
        runner.run(ctx -> assertThat(ctx).doesNotHaveBean(OtlpHttpSpanExporter.class));
    }

    @Test
    void skipsExporterWhenDisabled() {
        runner.withPropertyValues(
                "langfuse.enabled=false",
                "langfuse.public-key=pk-lf-test",
                "langfuse.secret-key=sk-lf-test"
        ).run(ctx -> assertThat(ctx).doesNotHaveBean(OtlpHttpSpanExporter.class));
    }

    @Test
    void basicAuthUsesPublicKeyAndSecretKey() {
        var expected = Base64.getEncoder().encodeToString(
                "pk-lf-test:sk-lf-test".getBytes(StandardCharsets.UTF_8));

        assertThat(LangfuseTracingConfig.basicAuth("pk-lf-test", "sk-lf-test"))
                .isEqualTo(expected);
    }

    @Test
    void tracesEndpointAppendsOtelPath() {
        assertThat(LangfuseTracingConfig.tracesEndpoint("https://cloud.langfuse.com/"))
                .isEqualTo("https://cloud.langfuse.com/api/public/otel/v1/traces");
    }
}
