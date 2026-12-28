package com.bankfake.ops.recovery;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PrometheusClientTest {

    WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    PrometheusClient client;

    @BeforeEach
    void start() {
        server.start();
        client = new PrometheusClient("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void byServiceSkipsNaN() {
        server.stubFor(get(urlPathEqualTo("/api/v1/query")).willReturn(okJson("""
                {"status":"success","data":{"resultType":"vector","result":[
                  {"metric":{"service":"account-service"},"value":[1,"12.5"]},
                  {"metric":{"service":"fraud-service"},"value":[1,"NaN"]},
                  {"metric":{},"value":[1,"3"]}]}}""")));

        assertThat(client.byService("x")).containsOnly(Map.entry("account-service", 12.5));
    }

    @Test
    void alertsParsesLabelsAndState() {
        server.stubFor(get(urlPathEqualTo("/api/v1/alerts")).willReturn(okJson("""
                {"status":"success","data":{"alerts":[
                  {"labels":{"alertname":"HeapAlto","familia":"causa","service":"account-service"},
                   "annotations":{"summary":"Heap acima de 85%"},"state":"firing",
                   "activeAt":"2026-12-28T10:00:00.123456789Z","value":"9e-01"}]}}""")));

        assertThat(client.alerts()).singleElement().satisfies(a -> {
            assertThat(a.labels()).containsEntry("alertname", "HeapAlto").containsEntry("familia", "causa");
            assertThat(a.summary()).isEqualTo("Heap acima de 85%");
            assertThat(a.state()).isEqualTo("firing");
            assertThat(a.activeAt()).isEqualTo(Instant.parse("2026-12-28T10:00:00.123456789Z"));
        });
    }
}
