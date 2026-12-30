package com.bankfake.ops.fault;

import com.bankfake.ops.events.OpsEvents;
import com.bankfake.ops.store.ActiveFaultEntity;
import com.bankfake.ops.store.ActiveFaultRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bankfake.ops.recovery.RecoveryCheck;
import com.bankfake.ops.recovery.RecoveryResult;
import com.bankfake.ops.recovery.RecoveryVerifier;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class FaultService {

    private static final Logger log = LoggerFactory.getLogger(FaultService.class);
    /** Parâmetro reservado: duração pedida (s), repassada aos handlers e gravada com a falha. */
    public static final String DURATION_PARAM = "_durationSeconds";
    private static final TypeReference<Map<String, String>> PARAMS = new TypeReference<>() { };

    private final Map<String, FaultHandler> handlers = new LinkedHashMap<>();
    private final ActiveFaultRepository repository;
    private final OpsEvents events;
    private final ProfileGuard profileGuard;
    private final ObjectMapper mapper;
    private final RecoveryVerifier verifier;
    private final Clock clock;
    /** Nome da verificação gravada em {@code recovery} quando a reversão falha (marca o FAILED como ainda vivo). */
    static final String REVERT_CHECK = "revert";
    /**
     * Reversões rodam num pool próprio, sem limite fixo: são curtas e críticas para a segurança, então nunca podem
     * esperar na fila atrás de verificações que bloqueiam até 180 s.
     */
    private final ExecutorService revertExecutor = Executors.newCachedThreadPool(daemon("fault-revert"));
    /** Cada verificação bloqueia uma thread até 180 s; este pool limitado só executa verificações. */
    private final ExecutorService verificationExecutor = Executors.newFixedThreadPool(8, daemon("fault-verification"));
    /** Serializa as transições de estado (checagem de conflito + gravação, e mudanças de estado). */
    private final Object lock = new Object();
    /**
     * Ids de falhas que receberam um pedido de correção enquanto o {@code inject} ainda rodava (estado INJECTING).
     * A correção só começa depois que o {@code inject} termina, para o {@code revert} nunca passar na frente dele.
     * Protegido por {@link #lock}.
     */
    private final Set<String> correctionRequested = new java.util.HashSet<>();

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    public FaultService(List<FaultHandler> handlers, ActiveFaultRepository repository, OpsEvents events,
                        ProfileGuard profileGuard, ObjectMapper mapper, RecoveryVerifier verifier, Clock clock) {
        handlers.forEach(h -> this.handlers.put(h.descriptor().id(), h));
        this.repository = repository;
        this.events = events;
        this.profileGuard = profileGuard;
        this.mapper = mapper;
        this.verifier = verifier;
        this.clock = clock;
    }

    public List<FaultDescriptor> catalog() {
        return handlers.values().stream().filter(FaultHandler::listedInCatalog).map(FaultHandler::descriptor)
                .map(d -> profileGuard.blockedReason(d).map(reason -> d.withAvailability(false, reason)).orElse(d))
                .toList();
    }

    /**
     * Falhas vivas: INJECTING, ACTIVE, CORRECTING e FAILED cuja reversão não completou (marca {@code revert} em
     * {@code recovery}). Uma falha FAILED só porque a injeção falhou, mas cuja reversão deu certo, não é listada.
     */
    public List<ActiveFault> active() {
        return liveEntities().stream().map(this::toDto).toList();
    }

    /** Caminho público (POST /api/faults): só aceita falhas listadas no catálogo. */
    public ActiveFault inject(String faultId, Map<String, String> params, Integer durationSeconds) {
        FaultHandler handler = handlers.get(faultId);
        if (handler == null || !handler.listedInCatalog()) {
            throw new FaultNotFoundException("falha desconhecida: " + faultId);
        }
        return injectInternal(faultId, params, durationSeconds);
    }

    /** Caminho interno (ex.: regras de endpoint personalizadas): aceita também falhas fora do catálogo. */
    public ActiveFault injectInternal(String faultId, Map<String, String> params, Integer requestedSeconds) {
        FaultHandler handler = handlers.get(faultId);
        if (handler == null) {
            throw new FaultNotFoundException("falha desconhecida: " + faultId);
        }
        Integer durationSeconds = requestedSeconds != null && requestedSeconds > 0 ? requestedSeconds
                : handler.defaultDuration().map(d -> (int) d.toSeconds()).orElse(null);
        profileGuard.check(handler.descriptor());
        Map<String, String> effective = withDefaults(handler.descriptor(), params);
        effective.remove(DURATION_PARAM);
        if (durationSeconds != null) {
            effective.put(DURATION_PARAM, String.valueOf(durationSeconds));
        }
        profileGuard.checkServices(handler.requiredServices(effective));
        handler.validate(effective);

        ActiveFault created;
        synchronized (lock) {
            Set<String> keys = handler.conflictKeys(effective);
            for (ActiveFaultEntity live : liveEntities()) {
                FaultHandler other = handlers.get(live.getFaultId());
                if (other != null && intersects(keys, other.conflictKeys(readParams(live)))) {
                    throw new FaultConflictException("conflita com " + live.getFaultId() + " ativa");
                }
            }
            Instant now = clock.instant();
            Instant expiresAt = durationSeconds != null ? now.plusSeconds(durationSeconds) : null;
            ActiveFaultEntity entity = new ActiveFaultEntity(UUID.randomUUID().toString(), faultId,
                    write(effective), now.toEpochMilli(), expiresAt == null ? null : expiresAt.toEpochMilli(),
                    FaultState.INJECTING, write(ActiveFault.Recovery.empty()));
            repository.save(entity);
            created = toDto(entity);
        }

        try {
            handler.inject(effective);
        } catch (RuntimeException e) {
            log.error("Falha ao injetar {}", faultId, e);
            ActiveFault failed = abortInjection(handler, created.id(), effective, e);
            events.publish("fault.failed", failed);
            throw new FaultInjectionException("falha ao injetar " + faultId + ": " + e.getMessage(), failed, e);
        }
        ActiveFault active;
        boolean correctNow;
        synchronized (lock) {
            ActiveFaultEntity entity = repository.findById(created.id()).orElseThrow();
            entity.setState(FaultState.ACTIVE);
            active = toDto(repository.save(entity));
            correctNow = correctionRequested.remove(created.id());
        }
        events.publish("fault.injected", active);
        if (correctNow) {
            // um correct/correctAll/expiração chegou durante o inject: agora o revert pode rodar, depois dele
            startCorrection(active.id());
        }
        return active;
    }

    /**
     * A injeção falhou. Se nada chegou ao alvo (conexão recusada, host desconhecido) não há o que desfazer; senão
     * tenta uma reversão rápida ({@link FaultHandler#rollbackInject}, sem esperar o serviço voltar: roda na thread
     * HTTP). Se ela também falhar, a falha segue visível como FAILED com reversão pendente.
     */
    private ActiveFault abortInjection(FaultHandler handler, String id, Map<String, String> effective,
                                       RuntimeException cause) {
        synchronized (lock) {
            correctionRequested.remove(id);
        }
        if (neverReachedTarget(cause)) {
            return transition(id, FaultState.FAILED);
        }
        try {
            handler.rollbackInject(effective);
            return transition(id, FaultState.FAILED);
        } catch (RuntimeException revertError) {
            log.error("Reversão após falha de injeção de {} ({}) também falhou; a falha segue visível: {}",
                    handler.descriptor().id(), id, revertError.getMessage(), revertError);
            return markRevertFailed(id, revertError);
        }
    }

    private static boolean neverReachedTarget(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException || t instanceof java.net.UnknownHostException) {
                return true;
            }
        }
        return false;
    }

    /**
     * Inicia a correção assíncrona; idempotente para falhas já em correção ou encerradas. Aceita ACTIVE e FAILED
     * com reversão pendente (repetir o DELETE refaz o {@code revert}).
     */
    public void correct(String activeId) {
        ActiveFaultEntity entity = repository.findById(activeId)
                .orElseThrow(() -> new FaultNotFoundException("falha ativa não encontrada: " + activeId));
        startCorrection(entity.getId());
    }

    public void correctAll() {
        liveEntities().forEach(e -> startCorrection(e.getId()));
    }

    /** Chamado pelo agendador: corrige as falhas ACTIVE cujo {@code expiresAt} já passou. */
    public void correctExpired() {
        long now = clock.millis();
        repository.findByStateAndExpiresAtLessThanEqualOrderByStartedAt(FaultState.ACTIVE, now)
                .forEach(e -> startCorrection(e.getId()));
    }

    /**
     * Reconciliação do boot: marca como CORRECTING toda falha deixada em ACTIVE ou CORRECTING (queda no meio da
     * correção) e também FAILED com reversão pendente, e agenda a reversão no {@code revertExecutor}. A reversão e
     * a verificação de recuperação são assíncronas: o retry do agente (até ~60 s) não pode segurar o boot.
     * Uma reversão que falha é registrada (FAILED, retentável); nunca impede o boot.
     */
    public void reconcileOnStartup() {
        for (ActiveFaultEntity e : liveEntities()) {
            ActiveFault correcting = beginCorrection(e.getId(), true);
            if (correcting == null) {
                continue;
            }
            log.warn("Revertendo falha {} ({}) deixada em {} antes do reinício", correcting.faultId(),
                    correcting.id(), e.getState());
            events.publish("fault.correcting", correcting);
            // assíncrono: a reversão pode esperar o agente voltar (retry de até ~60 s), e isso não pode segurar o boot
            revertExecutor.submit(() -> guarded(correcting, () -> runCorrection(correcting)));
        }
    }

    /** Grava as verificações e o estado final (RECOVERED ou RECOVERY_TIMEOUT) e publica o evento correspondente. */
    public ActiveFault completeRecovery(String id, RecoveryResult result) {
        ActiveFault done;
        synchronized (lock) {
            ActiveFaultEntity entity = repository.findById(id).orElseThrow();
            entity.setRecoveryJson(write(toRecovery(result.checks())));
            entity.setState(result.ok() ? FaultState.RECOVERED : FaultState.RECOVERY_TIMEOUT);
            done = toDto(repository.save(entity));
        }
        events.publish(result.ok() ? "fault.recovered" : "fault.recovery_timeout", done);
        return done;
    }

    private void startCorrection(String id) {
        ActiveFault correcting = beginCorrection(id, false);
        if (correcting == null) {
            return;
        }
        events.publish("fault.correcting", correcting);
        revertExecutor.submit(() -> guarded(correcting, () -> runCorrection(correcting)));
    }

    /** ACTIVE (e, na reconciliação, INJECTING/CORRECTING) ou FAILED pendente de reversão viram CORRECTING; outros: null. */
    private ActiveFault beginCorrection(String id, boolean includeCorrecting) {
        synchronized (lock) {
            ActiveFaultEntity current = repository.findById(id).orElse(null);
            if (current == null) {
                return null;
            }
            if (current.getState() == FaultState.INJECTING && !includeCorrecting) {
                correctionRequested.add(id); // o inject ainda roda: a correção começa quando ele terminar
                return null;
            }
            boolean accepted = current.getState() == FaultState.ACTIVE
                    || (includeCorrecting && (current.getState() == FaultState.CORRECTING
                            || current.getState() == FaultState.INJECTING))
                    || needsRevert(current);
            if (!accepted) {
                return null;
            }
            current.setState(FaultState.CORRECTING);
            current.setRecoveryJson(write(ActiveFault.Recovery.empty()));
            repository.save(current);
            return toDto(current);
        }
    }

    /** Exceções dentro do executor seriam engolidas pelo Future: registra e deixa a falha FAILED. */
    private void guarded(ActiveFault fault, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            log.error("Erro inesperado ao corrigir {} ({}): {}", fault.faultId(), fault.id(), e.getMessage(), e);
            try {
                events.publish("fault.failed", transition(fault.id(), FaultState.FAILED));
            } catch (RuntimeException inner) {
                log.error("Não foi possível marcar {} ({}) como FAILED", fault.faultId(), fault.id(), inner);
            }
        }
    }

    private void runCorrection(ActiveFault fault) {
        if (revertFault(fault)) {
            verificationExecutor.submit(() -> guarded(fault, () -> verifyAndFinish(fault)));
        }
    }

    /**
     * Executa o {@code revert}. Se lançar, registra em ERROR (faultId, id e causa), grava FAILED com a marca
     * {@code revert} em {@code recovery}, publica {@code fault.failed} e devolve false: a falha segue em
     * {@code /api/faults/active} e um novo DELETE refaz a reversão.
     */
    private boolean revertFault(ActiveFault fault) {
        FaultHandler handler = handlers.get(fault.faultId());
        if (handler == null) {
            log.warn("Sem handler para {} ({}); nada a reverter", fault.faultId(), fault.id());
            return true;
        }
        try {
            handler.revert(fault.params());
            return true;
        } catch (RuntimeException e) {
            log.error("Falha ao reverter {} ({}): {}", fault.faultId(), fault.id(), e.getMessage(), e);
            events.publish("fault.failed", markRevertFailed(fault.id(), e));
            return false;
        }
    }

    private void verifyAndFinish(ActiveFault fault) {
        RecoveryResult result = verifier.await(fault, checks -> {
            try {
                events.publish("fault.correcting", new ActiveFault(fault.id(), fault.faultId(), fault.params(),
                        fault.startedAt(), fault.expiresAt(), FaultState.CORRECTING, toRecovery(checks)));
            } catch (RuntimeException e) {
                log.warn("Não foi possível publicar o progresso da verificação de {} ({}): {}", fault.faultId(),
                        fault.id(), e.getMessage(), e);
            }
        });
        completeRecovery(fault.id(), result);
    }

    private ActiveFault markRevertFailed(String id, RuntimeException cause) {
        synchronized (lock) {
            ActiveFaultEntity entity = repository.findById(id).orElseThrow();
            entity.setState(FaultState.FAILED);
            entity.setRecoveryJson(write(new ActiveFault.Recovery(List.of(
                    new ActiveFault.Check(REVERT_CHECK, false, String.valueOf(cause.getMessage()))))));
            return toDto(repository.save(entity));
        }
    }

    private static ActiveFault.Recovery toRecovery(List<RecoveryCheck> checks) {
        return new ActiveFault.Recovery(checks.stream()
                .map(c -> new ActiveFault.Check(c.name(), c.ok(), c.value())).toList());
    }

    private boolean needsRevert(ActiveFaultEntity entity) {
        if (entity.getState() != FaultState.FAILED) {
            return false;
        }
        try {
            return mapper.readValue(entity.getRecoveryJson(), ActiveFault.Recovery.class).checks().stream()
                    .anyMatch(c -> REVERT_CHECK.equals(c.name()) && !c.ok());
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    private ActiveFault transition(String id, FaultState state) {
        synchronized (lock) {
            ActiveFaultEntity entity = repository.findById(id).orElseThrow();
            entity.setState(state);
            return toDto(repository.save(entity));
        }
    }

    private List<ActiveFaultEntity> liveEntities() {
        return repository.findByStateInOrderByStartedAt(
                Set.of(FaultState.INJECTING, FaultState.ACTIVE, FaultState.CORRECTING, FaultState.FAILED)).stream()
                .filter(e -> e.getState() != FaultState.FAILED || needsRevert(e)).toList();
    }

    private static boolean intersects(Set<String> a, Set<String> b) {
        return a.stream().anyMatch(b::contains);
    }

    private static Map<String, String> withDefaults(FaultDescriptor descriptor, Map<String, String> given) {
        Map<String, String> result = new HashMap<>();
        descriptor.params().forEach(p -> {
            if (p.defaultValue() != null) {
                result.put(p.name(), p.defaultValue());
            }
        });
        if (given != null) {
            result.putAll(given);
        }
        return result;
    }

    private ActiveFault toDto(ActiveFaultEntity e) {
        try {
            return new ActiveFault(e.getId(), e.getFaultId(), readParams(e), Instant.ofEpochMilli(e.getStartedAt()),
                    e.getExpiresAt() == null ? null : Instant.ofEpochMilli(e.getExpiresAt()), e.getState(),
                    mapper.readValue(e.getRecoveryJson(), ActiveFault.Recovery.class));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("estado corrompido para " + e.getId(), ex);
        }
    }

    private Map<String, String> readParams(ActiveFaultEntity e) {
        try {
            return mapper.readValue(e.getParamsJson(), PARAMS);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("parâmetros corrompidos para " + e.getId(), ex);
        }
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
