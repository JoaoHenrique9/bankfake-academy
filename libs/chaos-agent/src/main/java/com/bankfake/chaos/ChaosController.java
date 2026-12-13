package com.bankfake.chaos;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** API de controle do caos. Protegida por {@link ChaosTokenFilter}; todas as escritas são idempotentes (204). */
@RestController
public class ChaosController {

    private final RuleRegistry registry;
    private final ObjectProvider<JvmFault> jvmFaults;
    private final Map<String, Map<String, String>> jvmParams = new ConcurrentHashMap<>();

    public ChaosController(RuleRegistry registry, ObjectProvider<JvmFault> jvmFaults) {
        this.registry = registry;
        this.jvmFaults = jvmFaults;
    }

    @GetMapping("/chaos/state")
    public ChaosState state() {
        Map<String, Map<String, String>> active = new TreeMap<>();
        jvmFaults.orderedStream().filter(JvmFault::active)
                .forEach(f -> active.put(f.kind(), jvmParams.getOrDefault(f.kind(), Map.of())));
        return new ChaosState(registry.all(), active);
    }

    @PutMapping("/chaos/rules/{id}")
    public ResponseEntity<?> putRule(@PathVariable String id, @RequestBody EndpointRule body) {
        if (body.direction() == null || body.type() == null || body.target() == null
                || body.percent() < 0 || body.percent() > 100) {
            return problem(HttpStatus.BAD_REQUEST, "Requisição inválida",
                    "direction, type e target são obrigatórios e percent deve estar entre 0 e 100");
        }
        registry.put(new EndpointRule(id, body.direction(), body.method(), body.target(), body.type(),
                body.percent(), body.status(), body.latencyMs(), body.jitterMs(), body.expiresAt()));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/chaos/rules/{id}")
    public ResponseEntity<Void> deleteRule(@PathVariable String id) {
        registry.remove(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/chaos/jvm/{kind}")
    public ResponseEntity<?> startJvm(@PathVariable String kind,
                                      @RequestBody(required = false) Map<String, String> params) {
        Optional<JvmFault> fault = find(kind);
        if (fault.isEmpty()) {
            return unknownKind(kind);
        }
        Map<String, String> effective = params == null ? Map.of() : Map.copyOf(params);
        fault.get().start(effective);
        jvmParams.put(kind, effective);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/chaos/jvm/{kind}")
    public ResponseEntity<?> stopJvm(@PathVariable String kind) {
        Optional<JvmFault> fault = find(kind);
        if (fault.isEmpty()) {
            return unknownKind(kind);
        }
        fault.get().stop();
        jvmParams.remove(kind);
        return ResponseEntity.noContent().build();
    }

    /** Reseta tudo: regras e falhas de JVM. */
    @DeleteMapping("/chaos")
    public ResponseEntity<Void> reset() {
        registry.clear();
        jvmFaults.orderedStream().forEach(JvmFault::stop);
        jvmParams.clear();
        return ResponseEntity.noContent().build();
    }

    private Optional<JvmFault> find(String kind) {
        return jvmFaults.orderedStream().filter(f -> f.kind().equals(kind)).findFirst();
    }

    private static ResponseEntity<ProblemDetail> unknownKind(String kind) {
        return problem(HttpStatus.NOT_FOUND, "Recurso não encontrado", "Falha de JVM desconhecida: " + kind);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(title);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }
}
