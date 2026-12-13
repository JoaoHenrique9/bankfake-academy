package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.Direction;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.adapter.RuleType;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Regra OUTBOUND 503 em 100% das chamadas transfer → fraud, mais o kind {@code retry-storm}
 * (10 tentativas sem espera). A correção para o kind (restaura o retry) e remove a regra.
 */
public class RetryStormFault implements FaultHandler {

    static final String SERVICE = "transfer-service";
    static final String KIND = "retry-storm";

    private final FaultMeta meta;
    private final ChaosAgentClient agent;

    RetryStormFault(FaultMeta meta, ChaosAgentClient agent) {
        this.meta = meta;
        this.agent = agent;
    }

    static EndpointRule fraudOutage(String ruleId) {
        return new EndpointRule(ruleId, Direction.OUTBOUND, null, "fraud", RuleType.STATUS, 100, 503, 0, 0, null);
    }

    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor();
    }

    @Override
    public void inject(Map<String, String> params) {
        EndpointRule rule = fraudOutage(EndpointRuleFault.ruleId(meta.id()));
        agent.putRule(SERVICE, rule);
        agent.startJvm(SERVICE, KIND, Map.of());
    }

    @Override
    public void revert(Map<String, String> params) {
        undo(() -> agent.stopJvm(SERVICE, KIND), () -> agent.deleteRule(SERVICE, EndpointRuleFault.ruleId(meta.id())));
    }

    @Override
    public void rollbackInject(Map<String, String> params) {
        undo(() -> agent.abortJvm(SERVICE, KIND), () -> agent.abortRule(SERVICE, EndpointRuleFault.ruleId(meta.id())));
    }

    /** Tenta os dois desfazeres mesmo que o primeiro falhe, e lança a primeira falha (com a outra suprimida). */
    private static void undo(Runnable stopJvm, Runnable deleteRule) {
        RuntimeException failure = null;
        try {
            stopJvm.run();
        } catch (RuntimeException e) {
            failure = e;
        }
        try {
            deleteRule.run();
        } catch (RuntimeException e) {
            if (failure == null) {
                failure = e;
            } else {
                failure.addSuppressed(e);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        Set<String> keys = new HashSet<>(RuleKeys.of(SERVICE, fraudOutage("x")));
        keys.add("jvm:" + SERVICE + ":" + KIND);
        return keys;
    }
}
