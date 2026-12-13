package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.fault.ActiveFault;
import com.bankfake.ops.fault.FaultService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/endpoint-rules")
public class EndpointRuleController {

    public record CustomRuleRequest(String service, EndpointRule rule, Integer durationSeconds) {
    }

    /** O id vai no caminho do {@code /chaos/rules/<id>}: nada de {@code ../} ou {@code /}. */
    private static final java.util.regex.Pattern RULE_ID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final FaultService service;

    public EndpointRuleController(FaultService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ActiveFault create(@RequestBody CustomRuleRequest request) {
        EndpointRule rule = request.rule();
        if (request.service() == null || request.service().isBlank() || rule == null || rule.direction() == null
                || rule.type() == null || rule.target() == null || rule.target().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "informe service e rule com direction, target e type");
        }
        if (rule.id() != null && rule.id().startsWith("catalog-")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "ids de regra com prefixo catalog- são reservados ao catálogo");
        }
        if (rule.id() != null && !rule.id().isBlank() && !RULE_ID.matcher(rule.id()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "o id da regra deve ter de 1 a 64 caracteres: letras, números, '_' ou '-'");
        }
        if (rule.percent() < 0 || rule.percent() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "percent deve estar entre 0 e 100");
        }
        if (rule.id() == null || rule.id().isBlank()) {
            rule = new EndpointRule("custom-" + UUID.randomUUID(), rule.direction(), rule.method(), rule.target(),
                    rule.type(), rule.percent(), rule.status(), rule.latencyMs(), rule.jitterMs(), rule.expiresAt());
        }
        return service.injectInternal(CustomEndpointFault.ID, CustomEndpointFault.toParams(request.service(), rule),
                request.durationSeconds());
    }
}
