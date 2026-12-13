package com.bankfake.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.bankfake.account.dto.AccountResponse;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccountControllerIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=account");
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    TestRestTemplate rest;

    private AccountResponse createAccount(String initial) {
        ResponseEntity<AccountResponse> resp = rest.postForEntity("/accounts",
                Map.of("ownerUserId", "user-1", "initialBalance", new BigDecimal(initial)), AccountResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ResponseEntity<String> post(UUID id, String op, String amountJson) {
        return rest.postForEntity("/accounts/" + id + "/" + op, jsonEntity("{\"amount\":" + amountJson + "}"),
                String.class);
    }

    private static org.springframework.http.HttpEntity<String> jsonEntity(String body) {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        return new org.springframework.http.HttpEntity<>(body, headers);
    }

    @Test
    void createsAccountAndReturnsBalance() {
        AccountResponse created = createAccount("100.00");
        assertThat(created.id()).isNotNull();
        assertThat(created.ownerUserId()).isEqualTo("user-1");
        assertThat(created.balance()).isEqualByComparingTo("100.00");

        ResponseEntity<AccountResponse> got = rest.getForEntity("/accounts/" + created.id(), AccountResponse.class);
        assertThat(got.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(got.getBody().balance()).isEqualByComparingTo("100.00");

        // cache deve ser invalidado após débito
        assertThat(post(created.id(), "debit", "30.00").getStatusCode()).isEqualTo(HttpStatus.OK);
        AccountResponse after = rest.getForEntity("/accounts/" + created.id(), AccountResponse.class).getBody();
        assertThat(after.balance()).isEqualByComparingTo("70.00");
    }

    @Test
    void debitBelowZeroReturns422() {
        AccountResponse acc = createAccount("50.00");
        assertThat(post(acc.id(), "debit", "50.01").getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void unknownAccountReturns404() {
        UUID unknown = UUID.randomUUID();
        assertThat(rest.getForEntity("/accounts/" + unknown, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(post(unknown, "debit", "1.00").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void negativeAmountReturns400() {
        AccountResponse acc = createAccount("50.00");
        assertThat(post(acc.id(), "debit", "-5.00").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void zeroAmountReturns400() {
        AccountResponse acc = createAccount("50.00");
        assertThat(post(acc.id(), "credit", "0").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void threeDecimalsReturns400() {
        AccountResponse acc = createAccount("50.00");
        assertThat(post(acc.id(), "debit", "1.005").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void concurrentDebitsNeverGoNegative() throws Exception {
        AccountResponse acc = createAccount("100.00");
        ExecutorService pool = Executors.newFixedThreadPool(20);
        try {
            List<Callable<HttpStatus>> tasks = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                tasks.add(() -> HttpStatus.valueOf(post(acc.id(), "debit", "10.00").getStatusCode().value()));
            }
            long ok = 0;
            for (Future<HttpStatus> f : pool.invokeAll(tasks)) {
                if (f.get() == HttpStatus.OK) {
                    ok++;
                }
            }
            assertThat(ok).isEqualTo(10);
        } finally {
            pool.shutdownNow();
        }
        AccountResponse after = rest.getForEntity("/accounts/" + acc.id(), AccountResponse.class).getBody();
        assertThat(after.balance()).isEqualByComparingTo("0.00");
    }

    @Test
    void openApiDocsAvailable() {
        assertThat(rest.getForEntity("/v3/api-docs", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
