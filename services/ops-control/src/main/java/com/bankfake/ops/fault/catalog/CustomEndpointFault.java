package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.Direction;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.adapter.RuleType;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultDescriptor.Layer;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import com.bankfake.ops.fault.FaultHandler;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Regra de endpoint livre, vinda de {@code POST /api/endpoint-rules}. Os campos da regra viajam como
 * parâmetros da falha ativa (e por isso sobrevivem a um reinício). Fica fora do catálogo de 22 falhas.
 */
public class CustomEndpointFault implements FaultHandler {

    public static final String ID = "custom-endpoint";

    private final ChaosAgentClient agent;
    private final FaultDescriptor descriptor = new FaultDescriptor(ID, "Regra de endpoint personalizada",
            "Aplica uma regra de falha (status, latência, timeout, exceção ou corpo lento) a uma rota de um serviço.",
            Layer.ENDPOINT, Profile.lite, true, null, List.of());

    CustomEndpointFault(ChaosAgentClient agent) {
        this.agent = agent;
    }

    public static Map<String, String> toParams(String service, EndpointRule rule) {
        Map<String, String> p = new HashMap<>();
        p.put("service", service);
        p.put("ruleId", rule.id());
        p.put("direction", rule.direction().name());
        if (rule.method() != null) {
            p.put("method", rule.method());
        }
        p.put("target", rule.target());
        p.put("type", rule.type().name());
        p.put("percent", String.valueOf(rule.percent()));
        p.put("status", String.valueOf(rule.status()));
        p.put("latencyMs", String.valueOf(rule.latencyMs()));
        p.put("jitterMs", String.valueOf(rule.jitterMs()));
        if (rule.expiresAt() != null) {
            p.put("expiresAt", rule.expiresAt().toString());
        }
        return p;
    }

    static EndpointRule ruleFrom(Map<String, String> p) {
        return new EndpointRule(p.get("ruleId"), Direction.valueOf(p.get("direction")), p.get("method"),
                p.get("target"), RuleType.valueOf(p.get("type")), Integer.parseInt(p.get("percent")),
                Integer.parseInt(p.get("status")), Long.parseLong(p.get("latencyMs")),
                Long.parseLong(p.get("jitterMs")),
                p.get("expiresAt") == null ? null : Instant.parse(p.get("expiresAt")));
    }

    @Override
    public FaultDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public boolean listedInCatalog() {
        return false;
    }

    @Override
    public void inject(Map<String, String> params) {
        agent.putRule(params.get("service"), ruleFrom(params));
    }

    @Override
    public void revert(Map<String, String> params) {
        agent.deleteRule(params.get("service"), params.get("ruleId"));
    }

    @Override
    public void rollbackInject(Map<String, String> params) {
        agent.abortRule(params.get("service"), params.get("ruleId"));
    }

    @Override
    public Set<String> requiredServices(Map<String, String> params) {
        return Set.of(params.get("service"));
    }

    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return RuleKeys.of(params.get("service"), ruleFrom(params));
    }
}
