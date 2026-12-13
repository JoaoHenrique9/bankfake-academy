package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.fault.FaultDescriptor;
import com.bankfake.ops.fault.FaultHandler;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Regra de endpoint do chaos-agent com id determinístico ({@code catalog-<faultId>}). */
public class EndpointRuleFault implements FaultHandler {

    private final FaultMeta meta;
    private final ChaosAgentClient agent;
    private final String service;
    private final Function<Map<String, String>, EndpointRule> ruleFactory;

    EndpointRuleFault(FaultMeta meta, ChaosAgentClient agent, String service,
                      Function<Map<String, String>, EndpointRule> ruleFactory) {
        this.meta = meta;
        this.agent = agent;
        this.service = service;
        this.ruleFactory = ruleFactory;
    }

    static String ruleId(String faultId) {
        return "catalog-" + faultId;
    }

    @Override
    public FaultDescriptor descriptor() {
        return meta.descriptor();
    }

    @Override
    public void inject(Map<String, String> params) {
        agent.putRule(service, ruleFactory.apply(params));
    }

    @Override
    public void revert(Map<String, String> params) {
        agent.deleteRule(service, ruleId(meta.id()));
    }

    @Override
    public void rollbackInject(Map<String, String> params) {
        agent.abortRule(service, ruleId(meta.id()));
    }

    @Override
    public Set<String> requiredServices(Map<String, String> params) {
        return Set.of(service);
    }

    @Override
    public Set<String> conflictKeys(Map<String, String> params) {
        return RuleKeys.of(service, ruleFactory.apply(params));
    }
}
