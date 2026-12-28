package com.bankfake.ops.load;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.Direction;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.adapter.RuleType;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Latência e erro de base da carga, como regras do chaos-agent: o serviço fica mesmo mais lento e erra de verdade.
 * O agente aplica a primeira regra que casa, por ordem de id. O prefixo {@code zz-} deixa qualquer falha injetada na
 * frente, e o erro vem antes da latência para as duas valerem na mesma rota. As regras expiram junto com a carga, então
 * somem sozinhas se o ops-control cair.
 */
@Component
public class BaseRules {

    private static final Logger log = LoggerFactory.getLogger(BaseRules.class);
    static final String ERROR_RULE = "zz-load-1-error";
    static final String LATENCY_RULE = "zz-load-2-latency";

    private final ChaosAgentClient agent;

    public BaseRules(ChaosAgentClient agent) {
        this.agent = agent;
    }

    public void install(LoadConfig config, Instant expiresAt) {
        targets(config).forEach((service, operation) -> {
            if (config.baseErrorPercent() > 0) {
                agent.putRule(service, new EndpointRule(ERROR_RULE, Direction.INBOUND, operation.method(),
                        operation.route(), RuleType.STATUS, config.baseErrorPercent(), 500, 0, 0, expiresAt));
            }
            if (config.baseLatencyMs() > 0) {
                agent.putRule(service, new EndpointRule(LATENCY_RULE, Direction.INBOUND, operation.method(),
                        operation.route(), RuleType.LATENCY, 100, 0, config.baseLatencyMs(),
                        config.baseLatencyMs() / 5, expiresAt));
            }
        });
    }

    /** Melhor esforço, uma tentativa por regra: se o serviço não responder, a expiração resolve. */
    public void remove(LoadConfig config) {
        Collection<String> services = targets(config).keySet();
        for (String service : services) {
            if (config.baseErrorPercent() > 0) {
                removeQuietly(service, ERROR_RULE);
            }
            if (config.baseLatencyMs() > 0) {
                removeQuietly(service, LATENCY_RULE);
            }
        }
    }

    private void removeQuietly(String service, String rule) {
        try {
            agent.abortRule(service, rule);
        } catch (RuntimeException e) {
            log.warn("Regra {} em {} não foi removida; expira sozinha: {}", rule, service, e.getMessage());
        }
    }

    /** Uma rota por serviço: transferência e interbancária usam a mesma. */
    private static Map<String, LoadOperation> targets(LoadConfig config) {
        List<LoadOperation> operations = config.mix().operations();
        Map<String, LoadOperation> byService = new LinkedHashMap<>();
        operations.forEach(o -> byService.putIfAbsent(o.service(), o));
        return byService;
    }
}
