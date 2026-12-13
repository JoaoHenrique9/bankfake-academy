package com.bankfake.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayRoutingIT {

    static WireMockServer downstream;

    @Autowired
    WebTestClient client;

    @BeforeAll
    static void startDownstream() {
        downstream = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        downstream.start();
    }

    @AfterAll
    static void stopDownstream() {
        downstream.stop();
    }

    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry registry) {
        if (downstream == null) {
            downstream = new WireMockServer(WireMockConfiguration.options().dynamicPort());
            downstream.start();
        }
        registry.add("ACCOUNT_SERVICE_URL", downstream::baseUrl);
    }

    @Test
    void routesApiAccountsStrippingPrefix() {
        downstream.stubFor(get(urlEqualTo("/accounts/42"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":42}")));

        client.get().uri("/api/accounts/42")
                .header("X-Request-Id", "it-req-1")
                .header("X-User-Id", "maria")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Request-Id", "it-req-1")
                .expectBody().json("{\"id\":42}");

        downstream.verify(getRequestedFor(urlEqualTo("/accounts/42"))
                .withHeader("X-Request-Id", equalTo("it-req-1"))
                .withHeader("baggage", equalTo("requestId=it-req-1,userId=maria")));
    }

    @Test
    void chaosIsNotRouted() {
        downstream.stubFor(post(urlMatching(".*chaos.*"))
                .willReturn(aResponse().withStatus(204)));

        client.post().uri("/api/chaos/rules/x")
                .header("X-Chaos-Token", "qualquer")
                .exchange()
                .expectStatus().isNotFound();

        downstream.verify(0, postRequestedFor(urlMatching(".*chaos.*")));
    }
}
