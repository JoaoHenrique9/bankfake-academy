package com.bankfake.ops.adapter;

import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Cliente da API HTTP do Toxiproxy. */
@Component
public class ToxiproxyClient {

    private static final Logger log = LoggerFactory.getLogger(ToxiproxyClient.class);

    private final RestClient http;

    public ToxiproxyClient(@Value("${ops.toxiproxy.url:http://toxiproxy:8474}") String baseUrl) {
        this.http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(Http.factory())
                .build();
    }

    /** Adiciona (ou atualiza, se já existir) um toxic na direção do cliente (downstream). */
    public void addToxic(String proxy, String name, String type, Map<String, Object> attributes) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", type);
        body.put("stream", "downstream");
        body.put("toxicity", 1.0);
        body.put("attributes", attributes == null ? Map.of() : attributes);
        try {
            var response = http.post().uri("/proxies/{p}/toxics", proxy)
                    .contentType(MediaType.APPLICATION_JSON).body(body)
                    .retrieve()
                    .onStatus(s -> s.value() == 409, (req, res) -> { })
                    .toBodilessEntity();
            if (response.getStatusCode().value() == 409) {
                log.info("Toxic {} já existe no proxy {}; atualizando", name, proxy);
                http.post().uri("/proxies/{p}/toxics/{t}", proxy, name)
                        .contentType(MediaType.APPLICATION_JSON).body(body)
                        .retrieve().toBodilessEntity();
            }
        } catch (RestClientException e) {
            throw new AdapterException("falha ao adicionar toxic " + name + " em " + proxy, e);
        }
    }

    /** Remove o toxic; se o toxic ou o proxy não existe, não faz nada. */
    public void removeToxic(String proxy, String name) {
        try {
            http.delete().uri("/proxies/{p}/toxics/{t}", proxy, name)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                        if (res.getStatusCode().value() != 404) {
                            throw new AdapterException("Toxiproxy respondeu " + res.getStatusCode());
                        }
                        log.info("Toxic {} não existe no proxy {}; nada a remover", name, proxy);
                    })
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw new AdapterException("falha ao remover toxic " + name + " de " + proxy, e);
        }
    }
}
