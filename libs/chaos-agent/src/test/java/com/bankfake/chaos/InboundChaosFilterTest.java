package com.bankfake.chaos;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InboundChaosFilterTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private InboundChaosFilter filterWith(RuleRegistry registry) {
        return new InboundChaosFilter(registry, meters);
    }

    private MockHttpServletResponse call(InboundChaosFilter filter, String method, String uri) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, uri), response, new MockFilterChain());
        return response;
    }

    private static EndpointRule rule(String method, String target, RuleType type, int percent, int status,
                                     long latencyMs, long jitterMs) {
        return new EndpointRule("r", Direction.INBOUND, method, target, type, percent, status, latencyMs,
                jitterMs, null);
    }

    @Test
    void statusRuleAppliesToPercentOfMatchingRequests() throws Exception {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule("POST", "/transfers", RuleType.STATUS, 100, 503, 0, 0));
        InboundChaosFilter filter = filterWith(registry);

        MockHttpServletResponse hit = call(filter, "POST", "/transfers");
        assertThat(hit.getStatus()).isEqualTo(503);
        assertThat(hit.getContentType()).startsWith("application/problem+json");
        assertThat(call(filter, "GET", "/transfers/x").getStatus()).isEqualTo(200);
        assertThat(meters.get("bankfake.chaos.applied").tag("rule", "r").tag("type", "STATUS").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void percentZeroNeverFires() throws Exception {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule(null, "/**", RuleType.STATUS, 0, 500, 0, 0));
        InboundChaosFilter filter = filterWith(registry);
        for (int i = 0; i < 200; i++) {
            assertThat(call(filter, "GET", "/transfers").getStatus()).isEqualTo(200);
        }
    }

    @Test
    void percentIsApproximate() throws Exception {
        RuleRegistry registry = new RuleRegistry(new Random(42), Clock.systemUTC());
        registry.put(rule(null, "/**", RuleType.STATUS, 30, 500, 0, 0));
        InboundChaosFilter filter = filterWith(registry);
        int failures = 0;
        for (int i = 0; i < 1000; i++) {
            if (call(filter, "GET", "/transfers").getStatus() == 500) {
                failures++;
            }
        }
        assertThat(failures).isBetween(250, 350);
    }

    @Test
    void latencyRuleDelaysWithinJitter() throws Exception {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule(null, "/**", RuleType.LATENCY, 100, 0, 200, 50));
        InboundChaosFilter filter = filterWith(registry);

        long start = System.nanoTime();
        MockHttpServletResponse response = call(filter, "GET", "/accounts/1");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(elapsedMs).isBetween(150L, 300L);
    }

    @Test
    void exceptionRuleBecomes500ProblemJson() throws Exception {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule(null, "/**", RuleType.EXCEPTION, 100, 0, 0, 0));

        MockHttpServletResponse response = call(filterWith(registry), "GET", "/accounts/1");
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentType()).startsWith("application/problem+json");
    }

    @Test
    void timeoutRuleSleepsThen504() throws Exception {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule(null, "/**", RuleType.TIMEOUT, 100, 0, 100, 0));

        long start = System.nanoTime();
        MockHttpServletResponse response = call(filterWith(registry), "GET", "/accounts/1");
        assertThat(response.getStatus()).isEqualTo(504);
        assertThat((System.nanoTime() - start) / 1_000_000).isGreaterThanOrEqualTo(90L);
    }

    @Test
    void slowBodyWritesInChunksWithPauses() throws Exception {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule(null, "/**", RuleType.SLOW_BODY, 100, 0, 160, 0)); // 10 ms entre pedaços
        InboundChaosFilter filter = filterWith(registry);
        byte[] payload = new byte[64 * 5];
        java.util.Arrays.fill(payload, (byte) 'a');

        MockHttpServletResponse response = new MockHttpServletResponse();
        long start = System.nanoTime();
        filter.doFilter(new MockHttpServletRequest("GET", "/accounts/1"), response, new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res)
                    throws java.io.IOException {
                res.getOutputStream().write(payload);
            }
        });
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(response.getContentAsByteArray()).hasSize(payload.length);
        assertThat(elapsedMs).isGreaterThanOrEqualTo(35L); // 4 pausas de 10 ms
    }

    @Test
    void chaosPathsAreNeverAffected() throws Exception {
        RuleRegistry registry = new RuleRegistry();
        registry.put(rule(null, "/**", RuleType.STATUS, 100, 500, 0, 0));
        InboundChaosFilter filter = filterWith(registry);

        assertThat(call(filter, "GET", "/chaos/state").getStatus()).isEqualTo(200);
        assertThat(call(filter, "GET", "/actuator/health").getStatus()).isEqualTo(200);
        assertThat(call(filter, "GET", "/transfers").getStatus()).isEqualTo(500);
    }
}
