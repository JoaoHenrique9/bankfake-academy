package com.bankfake.ops.recovery;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Consultas instantâneas à API HTTP do Prometheus ({@code /api/v1/query}). */
@Component
public class PrometheusClient {

    static final String ERROR_RATIO_QUERY = "sum(rate(http_server_requests_seconds_count{status=~\"5..\"}[1m]))"
            + " / sum(rate(http_server_requests_seconds_count[1m]))";
    static final String CAUSE_ALERTS_QUERY = "ALERTS{alertstate=\"firing\",familia=\"causa\"}";

    /** No lite, alertas marcados {@code perfil="full"} (ServicoOpcionalForaDoAr) disparam sempre e não contam. */
    static final String CAUSE_ALERTS_LITE_QUERY = "ALERTS{alertstate=\"firing\",familia=\"causa\",perfil!=\"full\"}";

    private final RestClient client;

    public PrometheusClient(@Value("${ops.prometheus.url:http://prometheus:9090}") String url) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    /** Razão de 5xx no último minuto; vazio quando não há tráfego (vetor vazio ou NaN). */
    public OptionalDouble errorRatio() {
        JsonNode result = query(ERROR_RATIO_QUERY);
        if (result.isEmpty()) {
            return OptionalDouble.empty();
        }
        double value = Double.parseDouble(result.get(0).path("value").path(1).asText());
        return Double.isNaN(value) ? OptionalDouble.empty() : OptionalDouble.of(value);
    }

    /** Nomes dos alertas {@code firing} com {@code familia="causa"} (no lite, sem os de {@code perfil="full"}). */
    public List<String> firingCauseAlerts(boolean liteProfile) {
        List<String> names = new ArrayList<>();
        query(liteProfile ? CAUSE_ALERTS_LITE_QUERY : CAUSE_ALERTS_QUERY).forEach(r -> names.add(r.path("metric").path("alertname").asText("?")));
        return names;
    }

    private JsonNode query(String promql) {
        JsonNode body = client.get().uri("/api/v1/query?query={q}", promql).retrieve().body(JsonNode.class);
        if (body == null || !"success".equals(body.path("status").asText())) {
            throw new IllegalStateException("resposta inválida do Prometheus");
        }
        return body.path("data").path("result");
    }
}
