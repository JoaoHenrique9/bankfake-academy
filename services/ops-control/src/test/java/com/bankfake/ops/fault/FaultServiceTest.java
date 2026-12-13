package com.bankfake.ops.fault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.bankfake.ops.events.OpsEvents;
import com.bankfake.ops.store.ActiveFaultRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@Import(FakeHandlersConfig.class)
class FaultServiceTest {

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry registry) throws IOException {
        var file = Files.createTempFile("ops-test", ".db");
        file.toFile().deleteOnExit();
        registry.add("ops.db-path", file::toString);
    }

    @Autowired FaultService service;
    @Autowired ActiveFaultRepository repository;
    @Autowired ObjectMapper mapper;
    @Autowired ProfileGuard profileGuard;
    @Autowired FakeFaultHandler redisDown;
    @Autowired FakeFaultHandler kafkaDown;
    @Autowired FakeFaultHandler circuitBreakerOpen;
    @Autowired FakeFaultHandler retryStorm;
    @SpyBean OpsEvents events;

    @BeforeEach
    void clean() {
        repository.deleteAll();
        List.of(redisDown, kafkaDown, circuitBreakerOpen, retryStorm).forEach(FakeFaultHandler::reset);
        org.mockito.Mockito.clearInvocations(events);
    }

    private List<String> publishedTypes() {
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(events, org.mockito.Mockito.atLeast(0))
                .publish(captor.capture(), org.mockito.ArgumentMatchers.any());
        return new ArrayList<>(captor.getAllValues());
    }

    @Test
    void injectPersistsActiveAndEmitsEvent() {
        ActiveFault fault = service.inject("redis-down", null, 60);

        assertThat(fault.state()).isEqualTo(FaultState.ACTIVE);
        assertThat(fault.params()).containsEntry("count", "5");
        assertThat(fault.expiresAt()).isNotNull();
        assertThat(repository.findById(fault.id())).isPresent();
        assertThat(service.active()).extracting(ActiveFault::id).containsExactly(fault.id());
        assertThat(redisDown.injected).hasValue(1);
        assertThat(publishedTypes()).containsExactly("fault.injected");
    }

    @Test
    void sameFaultTwiceIs409AndInjectsOnce() {
        service.inject("redis-down", Map.of(), null);

        assertThatThrownBy(() -> service.inject("redis-down", Map.of(), null))
                .isInstanceOf(FaultConflictException.class)
                .hasMessage("conflita com redis-down ativa");
        assertThat(redisDown.injected).hasValue(1);
        assertThat(service.active()).hasSize(1);
    }

    @Test
    void conflictingKeysAre409() {
        service.inject("circuit-breaker-open", Map.of(), null);

        assertThatThrownBy(() -> service.inject("retry-storm", Map.of(), null))
                .isInstanceOf(FaultConflictException.class)
                .hasMessage("conflita com circuit-breaker-open ativa");
        assertThat(retryStorm.injected).hasValue(0);
    }

    @Test
    void fullOnlyFaultInLiteIs409WithMessage() {
        FaultService lite = new FaultService(List.of(kafkaDown, redisDown), repository, events,
                new ProfileGuard("lite"), mapper);

        assertThatThrownBy(() -> lite.inject("kafka-down", Map.of(), null))
                .isInstanceOf(FaultConflictException.class)
                .hasMessage("requer perfil completo");
        assertThat(kafkaDown.injected).hasValue(0);
        assertThat(lite.inject("redis-down", Map.of(), null).state()).isEqualTo(FaultState.ACTIVE);
        assertThat(profileGuard).isNotNull();
    }

    @Test
    void unknownFaultIsNotFound() {
        assertThatThrownBy(() -> service.inject("nope", Map.of(), null)).isInstanceOf(FaultNotFoundException.class);
    }

    @Test
    void injectFailureMarksFailedAndRevertsBestEffort() {
        redisDown.failOnInject = true;

        assertThatThrownBy(() -> service.inject("redis-down", Map.of(), null))
                .isInstanceOfSatisfying(FaultInjectionException.class,
                        e -> assertThat(e.fault().state()).isEqualTo(FaultState.FAILED));

        assertThat(redisDown.reverted).hasValue(1);
        assertThat(service.active()).isEmpty();
        assertThat(repository.findAll()).singleElement().extracting("state").isEqualTo(FaultState.FAILED);
        assertThat(publishedTypes()).containsExactly("fault.failed");
        // a falha não ocupa mais o alvo
        redisDown.failOnInject = false;
        assertThat(service.inject("redis-down", Map.of(), null).state()).isEqualTo(FaultState.ACTIVE);
    }

    @Test
    void correctRevertsAsyncAndEndsRecovered() {
        ActiveFault fault = service.inject("redis-down", Map.of(), null);
        service.correct(fault.id());
        service.correct(fault.id()); // idempotente

        await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                .isEqualTo(FaultState.RECOVERED));
        assertThat(redisDown.reverted).hasValue(1);
        assertThat(publishedTypes()).containsExactly("fault.injected", "fault.correcting", "fault.recovered");
        assertThat(service.active()).isEmpty();
    }

    @Test
    void correctAllRevertsEveryLiveFault() {
        service.inject("redis-down", Map.of(), null);
        service.inject("kafka-down", Map.of(), null);

        service.correctAll();

        await().untilAsserted(() -> assertThat(service.active()).isEmpty());
        await().untilAsserted(() -> assertThat(redisDown.reverted.get() + kafkaDown.reverted.get()).isEqualTo(2));
    }

    @Test
    void correctUnknownIdIsNotFound() {
        assertThatThrownBy(() -> service.correct("missing")).isInstanceOf(FaultNotFoundException.class);
        assertThat(Collections.unmodifiableList(publishedTypes())).isEmpty();
    }
}
