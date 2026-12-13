package com.bankfake.ops.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Cliente HTTP do {@code /chaos/*} que cada serviço Java expõe. */
@Component
public class ChaosAgentClient {

    private static final Logger log = LoggerFactory.getLogger(ChaosAgentClient.class);
    static final String TOKEN_HEADER = "X-Chaos-Token";
    /** O serviço pode estar reiniciando (OOMKilled durante a falha): 12 tentativas a cada 5 s esperam até 1 min. */
    static final int REVERT_ATTEMPTS = 12;
    static final Duration REVERT_WAIT = Duration.ofSeconds(5);

    private final RestClient http = RestClient.builder().requestFactory(Http.factory()).build();
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final Map<String, String> urls;
    private final String token;
    private final Duration revertWait;

    @Autowired
    public ChaosAgentClient(AdapterProperties props) {
        this(props, REVERT_WAIT);
    }

    ChaosAgentClient(AdapterProperties props, Duration revertWait) {
        this.revertWait = revertWait;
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

    /** Desfaz uma injeção que falhou: uma tentativa só (não espera o serviço voltar) e 404 é "nada a desfazer". */
    public void abortRule(String service, String ruleId) {
        sendWithAttempts("DELETE", service, "/chaos/rules/" + ruleId, null, true, 1);
    }

    public void abortJvm(String service, String kind) {
        sendWithAttempts("DELETE", service, "/chaos/jvm/" + kind, null, true, 1);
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

    /**
     * Desfazer é idempotente e o estado do agente vive só no processo: se o serviço morreu e reinicia, a falha já
     * sumiu, mas o DELETE precisa esperar ele voltar. Só falha de conexão é repetida (uma resposta de erro, como
     * 401, é definitiva) e só no desfazer: a injeção não é repetida.
     */
    private void send(String method, String service, String path, Object body, boolean missingIsOk) {
        sendWithAttempts(method, service, path, body, missingIsOk, missingIsOk ? REVERT_ATTEMPTS : 1);
    }

    private void sendWithAttempts(String method, String service, String path, Object body, boolean missingIsOk,
                                  int attempts) {
        for (int attempt = 1; ; attempt++) {
            try {
                sendOnce(method, service, path, body, missingIsOk);
                return;
            } catch (AdapterException e) {
                if (attempt >= attempts || !(e.getCause() instanceof ResourceAccessException)) {
                    throw e;
                }
                log.info("{} sem resposta em {} {} (tentativa {}/{}); aguardando o serviço voltar",
                        service, method, path, attempt, attempts);
                try {
                    Thread.sleep(revertWait.toMillis());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private void sendOnce(String method, String service, String path, Object body, boolean missingIsOk) {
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
