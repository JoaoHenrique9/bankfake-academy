package com.bankfake.ops.fault;

import com.bankfake.ops.events.OpsEvents;
import com.bankfake.ops.store.ActiveFaultEntity;
import com.bankfake.ops.store.ActiveFaultRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private final ExecutorService correctionExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "fault-correction");
        t.setDaemon(true);
        return t;
    });
    /** Serializa as transições de estado (checagem de conflito + gravação, e mudanças de estado). */
    private final Object lock = new Object();

    public FaultService(List<FaultHandler> handlers, ActiveFaultRepository repository, OpsEvents events,
                        ProfileGuard profileGuard, ObjectMapper mapper) {
        handlers.forEach(h -> this.handlers.put(h.descriptor().id(), h));
        this.repository = repository;
        this.events = events;
        this.profileGuard = profileGuard;
        this.mapper = mapper;
    }

    public List<FaultDescriptor> catalog() {
        return handlers.values().stream().filter(FaultHandler::listedInCatalog).map(FaultHandler::descriptor).toList();
    }

    public List<ActiveFault> active() {
        return repository.findByStateInOrderByStartedAt(
                Set.of(FaultState.ACTIVE, FaultState.CORRECTING)).stream().map(this::toDto).toList();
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
    public ActiveFault injectInternal(String faultId, Map<String, String> params, Integer durationSeconds) {
        FaultHandler handler = handlers.get(faultId);
        if (handler == null) {
            throw new FaultNotFoundException("falha desconhecida: " + faultId);
        }
        profileGuard.check(handler.descriptor());
        Map<String, String> effective = withDefaults(handler.descriptor(), params);
        effective.remove(DURATION_PARAM);
        if (durationSeconds != null && durationSeconds > 0) {
            effective.put(DURATION_PARAM, String.valueOf(durationSeconds));
        }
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
            Instant now = Instant.now();
            Instant expiresAt = durationSeconds != null && durationSeconds > 0 ? now.plusSeconds(durationSeconds) : null;
            ActiveFaultEntity entity = new ActiveFaultEntity(UUID.randomUUID().toString(), faultId,
                    write(effective), now.toEpochMilli(), expiresAt == null ? null : expiresAt.toEpochMilli(),
                    FaultState.ACTIVE, write(ActiveFault.Recovery.empty()));
            repository.save(entity);
            created = toDto(entity);
        }

        try {
            handler.inject(effective);
        } catch (RuntimeException e) {
            log.error("Falha ao injetar {}", faultId, e);
            try {
                handler.revert(effective);
            } catch (RuntimeException revertError) {
                log.warn("Reversão após falha de injeção de {} também falhou", faultId, revertError);
            }
            ActiveFault failed = transition(created.id(), FaultState.FAILED);
            events.publish("fault.failed", failed);
            throw new FaultInjectionException("falha ao injetar " + faultId + ": " + e.getMessage(), failed, e);
        }
        events.publish("fault.injected", created);
        return created;
    }

    /** Inicia a correção assíncrona; idempotente para falhas já em correção ou encerradas. */
    public void correct(String activeId) {
        ActiveFaultEntity entity = repository.findById(activeId)
                .orElseThrow(() -> new FaultNotFoundException("falha ativa não encontrada: " + activeId));
        startCorrection(entity);
    }

    public void correctAll() {
        liveEntities().forEach(this::startCorrection);
    }

    private void startCorrection(ActiveFaultEntity entity) {
        ActiveFault correcting;
        synchronized (lock) {
            ActiveFaultEntity current = repository.findById(entity.getId()).orElse(null);
            if (current == null || current.getState() != FaultState.ACTIVE) {
                return;
            }
            current.setState(FaultState.CORRECTING);
            repository.save(current);
            correcting = toDto(current);
        }
        events.publish("fault.correcting", correcting);
        correctionExecutor.submit(() -> runCorrection(correcting));
    }

    private void runCorrection(ActiveFault fault) {
        FaultHandler handler = handlers.get(fault.faultId());
        try {
            if (handler != null) {
                handler.revert(fault.params());
            }
            // Task 8 troca esta etapa pela verificação de recuperação.
            events.publish("fault.recovered", transition(fault.id(), FaultState.RECOVERED));
        } catch (RuntimeException e) {
            log.error("Falha ao corrigir {} ({})", fault.faultId(), fault.id(), e);
            events.publish("fault.failed", transition(fault.id(), FaultState.FAILED));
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
        return repository.findByStateInOrderByStartedAt(Set.of(FaultState.ACTIVE, FaultState.CORRECTING));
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
