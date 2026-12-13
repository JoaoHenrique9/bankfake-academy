package com.bankfake.chaos;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/** Aplica regras INBOUND às requisições. Nunca afeta {@code /chaos/**} nem {@code /actuator/**}. */
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class InboundChaosFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(InboundChaosFilter.class);

    private final RuleRegistry registry;
    private final MeterRegistry meters;

    public InboundChaosFilter(RuleRegistry registry, MeterRegistry meters) {
        this.registry = registry;
        this.meters = meters;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return ChaosTokenFilter.isChaosPath(request)
                || (uri != null && (uri.equals("/actuator") || uri.startsWith("/actuator/")));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<RuleDecision> decision = registry.match(Direction.INBOUND, request.getMethod(),
                request.getRequestURI());
        if (decision.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        EndpointRule rule = decision.get().rule();
        log.warn("chaos_rule_applied ruleId={} type={}", rule.id(), rule.type());
        meters.counter("bankfake.chaos.applied", "rule", rule.id(), "type", rule.type().name()).increment();
        try {
            decision.get().apply();
        } catch (RuleDecision.InjectedStatus e) {
            ProblemResponses.write(response, e.status(), "Falha injetada", e.getMessage());
            return;
        } catch (IllegalStateException e) {
            ProblemResponses.write(response, 500, "Falha injetada", e.getMessage());
            return;
        }
        if (rule.type() == RuleType.SLOW_BODY) {
            chain.doFilter(request, new SlowBodyResponse(response, decision.get().chunkDelayMs()));
            return;
        }
        chain.doFilter(request, response);
    }
}
