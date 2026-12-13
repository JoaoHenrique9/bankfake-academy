package com.bankfake.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

@ExtendWith(OutputCaptureExtension.class)
class JsonLogFormatTest {

    private static final String MARKER = "falha-simulada-marker";

    @Test
    void emitsAllRequiredFields(CapturedOutput output) throws Exception {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(Config.class)
                .web(WebApplicationType.NONE)
                .bannerMode(org.springframework.boot.Banner.Mode.OFF)
                .properties("spring.application.name=test-svc")
                .run()) {
            MDC.put("trace_id", "0af7651916cd43dd8448eb211c80319c");
            MDC.put("span_id", "b7ad6b7169203331");
            MDC.put("requestId", "r1");
            MDC.put("userId", "u1");
            try {
                LoggerFactory.getLogger("teste").error(MARKER, new IllegalStateException("boom"));
            } finally {
                MDC.clear();
            }
        }

        String line = Arrays.stream(output.getOut().split("\\R"))
                .filter(l -> l.contains(MARKER))
                .findFirst()
                .orElseThrow(() -> new AssertionError("log não encontrado na saída: " + output.getOut()));

        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.fieldNames()).toIterable().contains(
                "timestamp", "level", "service", "traceId", "spanId",
                "requestId", "userId", "message", "exception");
        assertThat(json.get("service").asText()).isEqualTo("test-svc");
        assertThat(json.get("level").asText()).isEqualTo("ERROR");
        assertThat(json.get("traceId").asText()).isEqualTo("0af7651916cd43dd8448eb211c80319c");
        assertThat(json.get("spanId").asText()).isEqualTo("b7ad6b7169203331");
        assertThat(json.get("requestId").asText()).isEqualTo("r1");
        assertThat(json.get("userId").asText()).isEqualTo("u1");
        assertThat(json.get("message").asText()).isEqualTo(MARKER);
        assertThat(json.get("exception").asText()).contains("IllegalStateException", "boom");
    }

    @Configuration
    static class Config {
    }
}
