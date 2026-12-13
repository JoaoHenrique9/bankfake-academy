package com.bankfake.ops.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Cliente HTTP do {@code /chaos/*} que cada serviço Java expõe. */
@Component
public class ChaosAgentClient {

    private static final Logger log = LoggerFactory.getLogger(ChaosAgentClient.class);
    static final String TOKEN_HEADER = "X-Chaos-Token";

    private final RestClient http = RestClient.builder().requestFactory(Http.factory()).build();
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final Map<String, String> urls;
    private final String token;

    public ChaosAgentClient(AdapterProperties props) {
        this.urls = props.services().entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, e -> e.getValue().url()));
        this.token = props.chaosToken();
    }

    public void putRule(String service, EndpointRule rule) {
        send("PUT", service, "/chaos/rules/" + rule.id(), rule, false);
    }

    public void deleteRule(String service, String ruleId) {
        send("DELETE", service, "/chaos/rules/" + ruleId, null, true);
    }

    public void startJvm(String service, String kind, Map<String, String> params) {
        send("POST", service, "/chaos/jvm/" + kind, params == null ? Map.of() : params, false);
    }

    public void stopJvm(String service, String kind) {
        send("DELETE", service, "/chaos/jvm/" + kind, null, true);
    }

    public void reset(String service) {
        send("DELETE", service, "/chaos", null, true);
    }

    private void send(String method, String service, String path, Object body, boolean missingIsOk) {
        String base = urls.get(service);
        if (base == null) {
            throw new IllegalArgumentException("serviço sem URL configurada: " + service);
        }
        try {
            var spec = http.method(org.springframework.http.HttpMethod.valueOf(method))
                    .uri(base + path)
                    .header(TOKEN_HEADER, token);
            if (body != null) {
                spec = spec.contentType(MediaType.APPLICATION_JSON).body(mapper.writeValueAsString(body));
            }
            spec.retrieve()
                    .onStatus(HttpStatusCode::isError, (req, res) -> {
                        if (missingIsOk && res.getStatusCode().value() == 404) {
                            log.info("{} {} em {}: 404, nada a desfazer", method, path, service);
                            return;
                        }
                        throw new AdapterException(method + " " + path + " em " + service
                                + " respondeu " + res.getStatusCode());
                    })
                    .toBodilessEntity();
        } catch (RestClientException | com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AdapterException(method + " " + path + " em " + service + " falhou", e);
        }
    }
}
