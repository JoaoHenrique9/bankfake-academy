package com.bankfake.ops.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.ToxiproxyContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class ToxiproxyClientIT {

    @Container
    static final ToxiproxyContainer TOXIPROXY = new ToxiproxyContainer(
            DockerImageName.parse("ghcr.io/shopify/toxiproxy:2.9.0")
                    .asCompatibleSubstituteFor("ghcr.io/shopify/toxiproxy"))
            // a imagem construída localmente não traz CMD: sem isto o servidor escuta só em localhost
            .withCommand("-host=0.0.0.0");

    RestClient raw;
    ToxiproxyClient client;

    @BeforeEach
    void setUp() {
        String url = "http://" + TOXIPROXY.getHost() + ":" + TOXIPROXY.getMappedPort(8474);
        raw = RestClient.builder().baseUrl(url).build();
        client = new ToxiproxyClient(url);
        raw.delete().uri("/proxies/pg").retrieve().onStatus(s -> true, (q, r) -> { }).toBodilessEntity();
        raw.post().uri("/proxies").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", "pg", "listen", "0.0.0.0:18666", "upstream", "localhost:5432"))
                .retrieve().toBodilessEntity();
    }

    private String toxics() {
        return raw.get().uri("/proxies/pg/toxics").retrieve().body(String.class);
    }

    @Test
    void addAndRemoveLatency() {
        client.addToxic("pg", "slow", "latency", Map.of("latency", 800, "jitter", 0));
        assertThat(toxics()).contains("\"name\":\"slow\"").contains("\"latency\":800");

        // adicionar de novo é idempotente e atualiza o valor
        client.addToxic("pg", "slow", "latency", Map.of("latency", 900, "jitter", 0));
        assertThat(toxics()).contains("\"latency\":900");

        client.removeToxic("pg", "slow");
        assertThat(toxics()).doesNotContain("slow");
    }

    @Test
    void removeMissingToxicIsNoop() {
        assertThatCode(() -> client.removeToxic("pg", "nao-existe")).doesNotThrowAnyException();
        assertThatCode(() -> client.removeToxic("proxy-que-nao-existe", "x")).doesNotThrowAnyException();
    }
}
