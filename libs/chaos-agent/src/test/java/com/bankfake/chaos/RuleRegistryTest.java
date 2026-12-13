package com.bankfake.chaos;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RuleRegistryTest {

    static EndpointRule rule(String id, Direction d, String method, String target, int percent, Instant exp) {
        return new EndpointRule(id, d, method, target, RuleType.STATUS, percent, 500, 0, 0, exp);
    }

    @Test
    void expiredRuleIsIgnoredAndPurged() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        RuleRegistry registry = new RuleRegistry(new Random(1), Clock.fixed(now, ZoneOffset.UTC));
        registry.put(rule("old", Direction.INBOUND, null, "/**", 100, now.minusSeconds(1)));
        registry.put(rule("live", Direction.INBOUND, null, "/x", 100, now.plusSeconds(60)));

        assertThat(registry.match(Direction.INBOUND, "GET", "/y")).isEmpty();
        assertThat(registry.all()).extracting(EndpointRule::id).containsExactly("live");
    }

    @Test
    void matchesByDirectionMethodAndTarget() {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule("in", Direction.INBOUND, "GET", "/accounts/*", 100, null));
        registry.put(rule("out", Direction.OUTBOUND, null, "fraud", 100, null));

        assertThat(registry.match(Direction.INBOUND, "GET", "/accounts/1")).isPresent();
        assertThat(registry.match(Direction.INBOUND, "POST", "/accounts/1")).isEmpty();
        assertThat(registry.match(Direction.INBOUND, "GET", "/accounts/1/x")).isEmpty();
        assertThat(registry.match(Direction.OUTBOUND, "POST", "fraud")).isPresent();
        assertThat(registry.match(Direction.OUTBOUND, "POST", "account")).isEmpty();
    }
}
