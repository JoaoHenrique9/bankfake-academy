package com.bankfake.account;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bankfake.account.dto.AccountResponse;
import com.bankfake.chaos.jvm.ConnectionPoolFault;
import com.bankfake.chaos.jvm.DeadlockFault;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.hikari.connection-timeout=5000")
class ChaosDbIT {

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
    @Autowired
    ConnectionPoolFault poolFault;
    @Autowired
    DeadlockFault deadlockFault;
    @Autowired
    MeterRegistry meters;
    @Autowired
    JdbcTemplate jdbc;

    @AfterEach
    void stopFaults() {
        poolFault.stop();
        deadlockFault.stop();
    }

    private double gauge(String name) {
        var g = meters.find(name).gauge();
        return g == null ? 0 : g.value();
    }

    @Test
    void connectionPoolExhaustsHikari() {
        // criada antes da falha e nunca lida, então não está no cache do Redis
        AccountResponse account = rest.postForEntity("/accounts",
                Map.of("ownerUserId", "user-1", "initialBalance", new BigDecimal("10.00")), AccountResponse.class)
                .getBody();

        poolFault.start(Map.of("holdSeconds", "120", "connections", "10"));
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .until(() -> gauge("hikaricp.connections.active") >= 10);

        CompletableFuture<ResponseEntity<String>> blocked = CompletableFuture.supplyAsync(
                () -> rest.getForEntity("/accounts/" + account.id(), String.class));
        Awaitility.await().atMost(Duration.ofSeconds(4)).until(() -> gauge("hikaricp.connections.pending") > 0);

        ResponseEntity<String> response = blocked.orTimeout(31, java.util.concurrent.TimeUnit.SECONDS).join();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        poolFault.stop();
        assertThat(poolFault.active()).isFalse();
        long start = System.nanoTime();
        ResponseEntity<String> ok = rest.getForEntity("/accounts/" + account.id(), String.class);
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void immediateStopReleasesConnectionsEvenWhenCancelRaces() {
        double baseline = gauge("hikaricp.connections.active");
        for (int round = 0; round < 5; round++) {
            poolFault.start(Map.of("holdSeconds", "120", "connections", "10"));
            poolFault.stop();
            assertThat(poolFault.active()).isFalse();
            Awaitility.await().atMost(Duration.ofSeconds(5))
                    .until(() -> gauge("hikaricp.connections.active") <= baseline);
        }
    }

    @Test
    void deadlockProducesSqlState40P01() {
        Logger logger = (Logger) LoggerFactory.getLogger(DeadlockFault.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            deadlockFault.start(Map.of());
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> appender.list.stream()
                    .anyMatch(e -> e.getFormattedMessage().contains("40P01")));
            assertThat(meters.get("bankfake.chaos.deadlocks").counter().count()).isGreaterThan(0);
            assertThat(appender.list).filteredOn(e -> e.getFormattedMessage().contains("40P01"))
                    .allMatch(e -> e.getLevel().toString().equals("WARN"));
            Integer chaosAccounts = jdbc.queryForObject(
                    "SELECT count(*) FROM account.accounts WHERE owner_user_id = 'chaos'", Integer.class);
            assertThat(chaosAccounts).isEqualTo(2);
        } finally {
            logger.detachAppender(appender);
        }
    }
}
