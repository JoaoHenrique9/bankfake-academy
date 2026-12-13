package com.bankfake.chaos;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.util.AntPathMatcher;

/** Regras ativas, em memória. Regras expiradas são ignoradas e removidas. */
public class RuleRegistry {

    private final Map<String, EndpointRule> rules = new ConcurrentHashMap<>();
    private final AntPathMatcher matcher = new AntPathMatcher();
    private final Random random;
    private final Clock clock;

    public RuleRegistry() {
        this(new Random(), Clock.systemUTC());
    }

    public RuleRegistry(Random random, Clock clock) {
        this.random = random;
        this.clock = clock;
    }

    public void put(EndpointRule rule) {
        rules.put(rule.id(), rule);
    }

    public void remove(String id) {
        rules.remove(id);
    }

    public void clear() {
        rules.clear();
    }

    public List<EndpointRule> all() {
        purgeExpired();
        return rules.values().stream().sorted(java.util.Comparator.comparing(EndpointRule::id)).toList();
    }

    /**
     * Primeira regra (por id) que casa com direção, método e alvo e que sorteia dentro do percentual.
     * INBOUND casa {@code target} como padrão Ant; OUTBOUND, por igualdade com o nome do cliente.
     */
    public Optional<RuleDecision> match(Direction direction, String method, String target) {
        for (EndpointRule rule : all()) {
            if (rule.direction() != direction) {
                continue;
            }
            if (rule.method() != null && !rule.method().equalsIgnoreCase(method)) {
                continue;
            }
            boolean targetMatches = direction == Direction.INBOUND
                    ? matcher.match(rule.target(), target)
                    : rule.target().equals(target);
            if (targetMatches && roll(rule.percent())) {
                return Optional.of(new RuleDecision(rule));
            }
        }
        return Optional.empty();
    }

    private boolean roll(int percent) {
        if (percent <= 0) {
            return false;
        }
        return percent >= 100 || random.nextInt(100) < percent;
    }

    private void purgeExpired() {
        var now = clock.instant();
        rules.values().removeIf(r -> r.expiresAt() != null && !r.expiresAt().isAfter(now));
    }
}
