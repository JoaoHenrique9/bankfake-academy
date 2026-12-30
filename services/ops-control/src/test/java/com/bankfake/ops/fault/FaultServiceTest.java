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
@Import({FakeHandlersConfig.class, StubRecoveryConfig.class})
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
    @Autowired com.bankfake.ops.recovery.RecoveryVerifier verifier;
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
    void reconcileOnStartupDoesNotBlockWhileRevertWaitsForAgent() {
        ActiveFault fault = service.inject("redis-down", Map.of(), null);
        var gate = new java.util.concurrent.CountDownLatch(1);
        redisDown.revertGate = gate; // revert preso, como um agente fora do ar com retry

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(3),
                service::reconcileOnStartup);

        assertThat(repository.findById(fault.id()).orElseThrow().getState()).isEqualTo(FaultState.CORRECTING);
        assertThat(redisDown.reverted).hasValue(0);
        gate.countDown();
        await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                .isEqualTo(FaultState.RECOVERED));
        assertThat(redisDown.reverted).hasValue(1);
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
    void handlerDefaultDurationExpiresTheFaultUnlessAnotherIsRequested() {
        redisDown.defaultDuration = java.time.Duration.ofMinutes(10);

        ActiveFault byDefault = service.inject("redis-down", Map.of(), null);
        assertThat(byDefault.expiresAt()).isEqualTo(byDefault.startedAt().plusSeconds(600));
        assertThat(byDefault.params()).containsEntry("_durationSeconds", "600");

        repository.deleteAll();
        ActiveFault requested = service.inject("redis-down", Map.of(), 60);
        assertThat(requested.expiresAt()).isEqualTo(requested.startedAt().plusSeconds(60));

        redisDown.defaultDuration = null;
        repository.deleteAll();
        assertThat(service.inject("redis-down", Map.of(), null).expiresAt()).isNull();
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
                ProfileGuardTest.lite(), mapper, verifier, java.time.Clock.systemUTC());

        assertThatThrownBy(() -> lite.inject("kafka-down", Map.of(), null))
                .isInstanceOf(FaultConflictException.class)
                .hasMessage("requer perfil completo");
        assertThat(kafkaDown.injected).hasValue(0);
        assertThat(lite.inject("redis-down", Map.of(), null).state()).isEqualTo(FaultState.ACTIVE);
        assertThat(profileGuard).isNotNull();
    }

    @Test
    void catalogMarksFullOnlyFaultsUnavailableInLite() {
        FaultService lite = new FaultService(List.of(kafkaDown, redisDown), repository, events,
                ProfileGuardTest.lite(), mapper, verifier, java.time.Clock.systemUTC());

        assertThat(lite.catalog()).filteredOn(d -> d.id().equals("kafka-down")).singleElement().satisfies(d -> {
            assertThat(d.available()).isFalse();
            assertThat(d.unavailableReason()).isEqualTo("requer perfil completo");
        });
        assertThat(lite.catalog()).filteredOn(d -> d.id().equals("redis-down")).singleElement()
                .satisfies(d -> assertThat(d.available()).isTrue());
        // no perfil completo nada é bloqueado por perfil
        assertThat(service.catalog()).filteredOn(d -> d.id().equals("kafka-down")).singleElement()
                .satisfies(d -> assertThat(d.available()).isTrue());
    }

    @Test
    void failedInjectionRollsBackWithTheNonRetryingPath() {
        redisDown.failOnInject = true;

        assertThatThrownBy(() -> service.inject("redis-down", Map.of(), null))
                .isInstanceOf(FaultInjectionException.class);

        assertThat(redisDown.aborted).hasValue(1);
    }

    @Test
    void injectionThatNeverReachedTheTargetIsNotLeftPendingAndSkipsTheRollback() {
        redisDown.injectError = new com.bankfake.ops.adapter.AdapterException("PUT em x falhou",
                new org.springframework.web.client.ResourceAccessException("I/O",
                        new java.net.UnknownHostException("fraud-service")));

        assertThatThrownBy(() -> service.inject("redis-down", Map.of(), null))
                .isInstanceOfSatisfying(FaultInjectionException.class,
                        e -> assertThat(e.fault().state()).isEqualTo(FaultState.FAILED));

        assertThat(redisDown.aborted).hasValue(0);
        assertThat(redisDown.reverted).hasValue(0);
        assertThat(service.active()).isEmpty();
    }

    @Test
    void correctionDuringInjectWaitsForInjectToFinishAndNeverRevertsBefore() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var gate = new java.util.concurrent.CountDownLatch(1);
        redisDown.injectEntered = entered;
        redisDown.injectGate = gate;
        var injecting = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> service.inject("redis-down", Map.of(), null));
        assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        // a linha já aparece em /active e aceita correct/correctAll, mas nada reverte enquanto o inject roda
        List<ActiveFault> live = service.active();
        assertThat(live).singleElement().satisfies(f -> assertThat(f.state()).isEqualTo(FaultState.INJECTING));
        service.correct(live.get(0).id());
        service.correctAll();
        service.correctExpired();
        Thread.sleep(300);
        assertThat(redisDown.reverted).hasValue(0);
        assertThat(repository.findById(live.get(0).id()).orElseThrow().getState()).isEqualTo(FaultState.INJECTING);

        gate.countDown();
        ActiveFault created = injecting.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(created.state()).isEqualTo(FaultState.ACTIVE);

        await().untilAsserted(() -> assertThat(repository.findById(created.id()).orElseThrow().getState())
                .isEqualTo(FaultState.RECOVERED));
        assertThat(redisDown.calls).containsExactly("inject:start", "inject:end", "revert");
        assertThat(redisDown.reverted).hasValue(1);
        assertThat(publishedTypes()).containsExactly("fault.injected", "fault.correcting", "fault.recovered");
    }

    @Test
    void correctionRequestedDuringAFailingInjectLeavesNothingPending() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var gate = new java.util.concurrent.CountDownLatch(1);
        redisDown.injectEntered = entered;
        redisDown.injectGate = gate;
        redisDown.failOnInject = true;
        var injecting = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> service.inject("redis-down", Map.of(), null));
        assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        service.correctAll();

        gate.countDown();
        assertThatThrownBy(() -> injecting.get(5, java.util.concurrent.TimeUnit.SECONDS))
                .hasCauseInstanceOf(FaultInjectionException.class);

        assertThat(service.active()).isEmpty();
        // um novo ciclo inject/correct funciona: o pedido de correção antigo não vazou
        redisDown.failOnInject = false;
        redisDown.injectGate = null;
        ActiveFault again = service.inject("redis-down", Map.of(), null);
        assertThat(again.state()).isEqualTo(FaultState.ACTIVE);
        Thread.sleep(200);
        assertThat(repository.findById(again.id()).orElseThrow().getState()).isEqualTo(FaultState.ACTIVE);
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

    @Test
    void revertFailureKeepsFaultVisibleLogsErrorAndRetryRerunsRevert() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(FaultService.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            ActiveFault fault = service.inject("redis-down", Map.of(), null);
            redisDown.failOnRevert = true;

            service.correct(fault.id());

            await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                    .isEqualTo(FaultState.FAILED));
            assertThat(service.active()).singleElement().satisfies(a -> {
                assertThat(a.id()).isEqualTo(fault.id());
                assertThat(a.state()).isEqualTo(FaultState.FAILED);
                assertThat(a.recovery().checks()).singleElement().satisfies(c -> {
                    assertThat(c.name()).isEqualTo("revert");
                    assertThat(c.ok()).isFalse();
                });
            });
            assertThat(appender.list).anySatisfy(e -> {
                assertThat(e.getLevel()).isEqualTo(ch.qos.logback.classic.Level.ERROR);
                assertThat(e.getFormattedMessage()).contains("redis-down").contains(fault.id())
                        .contains("docker indisponível");
            });
            assertThat(publishedTypes()).containsExactly("fault.injected", "fault.correcting", "fault.failed");

            redisDown.failOnRevert = false;
            service.correct(fault.id());

            await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                    .isEqualTo(FaultState.RECOVERED));
            assertThat(redisDown.reverted).hasValue(2);
            assertThat(service.active()).isEmpty();
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void failedFaultStillConflictsAndIsCorrectedByCorrectAll() {
        ActiveFault fault = service.inject("redis-down", Map.of(), null);
        redisDown.failOnRevert = true;
        service.correct(fault.id());
        await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                .isEqualTo(FaultState.FAILED));

        assertThatThrownBy(() -> service.inject("redis-down", Map.of(), null))
                .isInstanceOf(FaultConflictException.class);

        redisDown.failOnRevert = false;
        service.correctAll();
        await().untilAsserted(() -> assertThat(service.active()).isEmpty());
    }

    @Test
    void injectFailureWithFailingRevertStaysVisible() {
        redisDown.failOnInject = true;
        redisDown.failOnRevert = true;

        assertThatThrownBy(() -> service.inject("redis-down", Map.of(), null))
                .isInstanceOf(FaultInjectionException.class);

        assertThat(service.active()).singleElement().extracting(ActiveFault::state).isEqualTo(FaultState.FAILED);
    }

    @Test
    void exceptionInsideCorrectionIsLoggedAndMarksFailed() {
        ActiveFault fault = service.inject("redis-down", Map.of(), null);
        org.mockito.Mockito.doAnswer(inv -> {
            throw new IllegalStateException("prometheus quebrou");
        }).when(verifier).await(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        try {
            service.correct(fault.id());

            await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                    .isEqualTo(FaultState.FAILED));
            await().untilAsserted(() -> assertThat(publishedTypes()).contains("fault.failed"));
        } finally {
            org.mockito.Mockito.doAnswer(StubRecoveryConfig.RECOVERED).when(verifier)
                    .await(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    void completeRecoveryWritesChecksStateAndEvent() {
        ActiveFault fault = service.inject("redis-down", Map.of(), null);
        var checks = List.of(new com.bankfake.ops.recovery.RecoveryCheck("containers", false, "redis"));

        ActiveFault done = service.completeRecovery(fault.id(),
                new com.bankfake.ops.recovery.RecoveryResult(false, checks));

        assertThat(done.state()).isEqualTo(FaultState.RECOVERY_TIMEOUT);
        assertThat(done.recovery().checks()).containsExactly(new ActiveFault.Check("containers", false, "redis"));
        assertThat(repository.findById(fault.id()).orElseThrow().getRecoveryJson()).contains("redis");
        assertThat(publishedTypes()).containsExactly("fault.injected", "fault.recovery_timeout");
    }

    @Test
    void tenConcurrentCorrectionsAllRevertBeforeAnyVerificationCompletes() throws Exception {
        List<FakeFaultHandler> fakes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            fakes.add(new FakeFaultHandler("f" + i, FaultDescriptor.Profile.lite, java.util.Set.of("k" + i)));
        }
        var blockingVerifier = org.mockito.Mockito.mock(com.bankfake.ops.recovery.RecoveryVerifier.class);
        var release = new java.util.concurrent.CountDownLatch(1);
        var verifications = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(inv -> {
            verifications.incrementAndGet();
            release.await();
            return new com.bankfake.ops.recovery.RecoveryResult(true, List.of());
        }).when(blockingVerifier).await(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        FaultService svc = new FaultService(new ArrayList<FaultHandler>(fakes), repository, events,
                ProfileGuardTest.lite(), mapper, blockingVerifier, java.time.Clock.systemUTC());
        try {
            for (int i = 0; i < 10; i++) {
                svc.inject("f" + i, Map.of(), null);
            }
            svc.correctAll();

            await().untilAsserted(() -> assertThat(fakes).allSatisfy(f -> assertThat(f.reverted).hasValue(1)));
            // o pool de verificação (8) está saturado e nenhuma verificação terminou
            await().untilAsserted(() -> assertThat(verifications).hasValue(8));
            assertThat(repository.findAll()).allSatisfy(e -> assertThat(e.getState()).isEqualTo(FaultState.CORRECTING));
        } finally {
            release.countDown();
        }
        await().untilAsserted(() -> assertThat(repository.findAll())
                .allSatisfy(e -> assertThat(e.getState()).isEqualTo(FaultState.RECOVERED)));
    }

    @Test
    void progressPublishFailureDoesNotAbortVerification() {
        ActiveFault fault = service.inject("redis-down", Map.of(), null);
        org.mockito.Mockito.doAnswer(inv -> {
            java.util.function.Consumer<List<com.bankfake.ops.recovery.RecoveryCheck>> cb = inv.getArgument(1);
            cb.accept(List.of(new com.bankfake.ops.recovery.RecoveryCheck("containers", true, "ok")));
            return new com.bankfake.ops.recovery.RecoveryResult(true, List.of());
        }).when(verifier).await(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        // só o publish de progresso (com verificações) falha; o publish inicial de fault.correcting segue real
        org.mockito.Mockito.doAnswer(inv -> {
            if (!((ActiveFault) inv.getArgument(1)).recovery().checks().isEmpty()) {
                throw new IllegalStateException("sse caiu");
            }
            return inv.callRealMethod();
        }).when(events)
                .publish(org.mockito.ArgumentMatchers.eq("fault.correcting"), org.mockito.ArgumentMatchers.any());
        try {
            service.correct(fault.id());

            await().untilAsserted(() -> assertThat(repository.findById(fault.id()).orElseThrow().getState())
                    .isEqualTo(FaultState.RECOVERED));
        } finally {
            org.mockito.Mockito.doAnswer(StubRecoveryConfig.RECOVERED).when(verifier)
                    .await(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        }
    }
}
