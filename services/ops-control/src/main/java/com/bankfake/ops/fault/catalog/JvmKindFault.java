package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import com.bankfake.ops.fault.FaultInvalidParamException;
import com.bankfake.ops.fault.FaultParam;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Falha de JVM do chaos-agent ({@code POST /chaos/jvm/<kind>}); a correção é o {@code DELETE} do mesmo kind. */
public class JvmKindFault implements FaultHandler {

    private final FaultMeta meta;
    private final ChaosAgentClient agent;
    private final String service;
    private final String kind;

    JvmKindFault(FaultMeta meta, ChaosAgentClient agent, String service, String kind) {
        this.meta = meta;
        this.agent = agent;
        this.service = service;
        this.kind = kind;
    }

    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor();
    }

    /** Parâmetros numéricos viram 400 aqui, em vez de um 500 do agente que o ops-control reportaria como 502. */
    @Override
    public void validate(Map<String, String> params) {
        for (FaultParam p : meta.params()) {
            String value = params.get(p.name());
            if (value == null || value.isBlank() || value.trim().equals(p.defaultValue())) {
                continue;
            }
            try {
                Long.parseLong(value.trim());
            } catch (NumberFormatException e) {
                throw new FaultInvalidParamException(p.name() + " deve ser um número inteiro");
            }
        }
    }

    /** Só repassa ao agente os parâmetros que o catálogo declara. */
    @Override
    public void inject(Map<String, String> params) {
        Map<String, String> forAgent = new LinkedHashMap<>();
        for (FaultParam p : meta.params()) {
            String value = params.get(p.name());
            if (value != null) {
                forAgent.put(p.name(), value);
            }
        }
        agent.startJvm(service, kind, forAgent);
    }

    @Override
    public void revert(Map<String, String> params) {
        agent.stopJvm(service, kind);
    }

    @Override
    public void rollbackInject(Map<String, String> params) {
        agent.abortJvm(service, kind);
    }

    @Override
    public Set<String> requiredServices(Map<String, String> params) {
        return Set.of(service);
    }

    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return Set.of("jvm:" + service + ":" + kind);
    }
}
