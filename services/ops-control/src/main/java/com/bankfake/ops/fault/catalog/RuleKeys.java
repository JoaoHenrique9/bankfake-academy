package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.Direction;
import com.bankfake.ops.adapter.EndpointRule;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Chaves de conflito compartilhadas por toda regra de endpoint (do catálogo ou personalizada). */
final class RuleKeys {

    private RuleKeys() {
    }

    /** {@code rule:<service>:<direction>:<target>}, mais {@code outbound:<service>:<target>} nas regras de saída. */
    static Set<String> of(String service, EndpointRule rule) {
        String direction = rule.direction().name().toLowerCase(Locale.ROOT);
        Set<String> keys = new HashSet<>();
        keys.add("rule:" + service + ":" + direction + ":" + rule.target());
        if (rule.direction() == Direction.OUTBOUND) {
            keys.add("outbound:" + service + ":" + rule.target());
        }
        return keys;
    }
}
