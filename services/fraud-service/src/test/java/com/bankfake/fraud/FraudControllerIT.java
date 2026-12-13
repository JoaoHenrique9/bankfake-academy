package com.bankfake.fraud;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FraudControllerIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=fraud");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    TestRestTemplate rest;

    private ResponseEntity<String> check(String json) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity("/fraud/check", new HttpEntity<>(json, headers), String.class);
    }

    @Test
    void invalidAmountReturns400() {
        assertThat(check("{\"accountId\":\"acc-1\",\"amount\":-5.00}").getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(check("{\"accountId\":\"acc-1\",\"amount\":0}").getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(check("{\"accountId\":\"acc-1\",\"amount\":1.005}").getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(check("{\"accountId\":\"acc-1\"}").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void validCheckReturnsApprove() {
        ResponseEntity<String> resp = check("{\"accountId\":\"acc-it-ok\",\"amount\":25.50}");
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).contains("\"decision\":\"APPROVE\"").contains("\"score\":10");
    }
}
