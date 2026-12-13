package com.bankfake.chaos;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Aplica regras OUTBOUND às chamadas do {@code RestClient}. O cliente se identifica pelo header interno
 * {@value #CLIENT_HEADER}, que é removido antes de a requisição sair. Sem o header, passa direto.
 */
public class OutboundChaosInterceptor implements ClientHttpRequestInterceptor {

    public static final String CLIENT_HEADER = "X-Chaos-Client";

    private static final Logger log = LoggerFactory.getLogger(OutboundChaosInterceptor.class);

    private final RuleRegistry registry;
    private final MeterRegistry meters;

    public OutboundChaosInterceptor(RuleRegistry registry, MeterRegistry meters) {
        this.registry = registry;
        this.meters = meters;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        String client = request.getHeaders().getFirst(CLIENT_HEADER);
        if (client == null) {
            return execution.execute(request, body);
        }
        request.getHeaders().remove(CLIENT_HEADER);

        Optional<RuleDecision> decision = registry.match(Direction.OUTBOUND, request.getMethod().name(), client);
        if (decision.isEmpty()) {
            return execution.execute(request, body);
        }
        EndpointRule rule = decision.get().rule();
        log.warn("chaos_rule_applied ruleId={} type={} client={}", rule.id(), rule.type(), client);
        meters.counter("bankfake.chaos.applied", "rule", rule.id(), "type", rule.type().name()).increment();
        try {
            decision.get().apply();
        } catch (RuleDecision.InjectedStatus e) {
            if (rule.type() == RuleType.TIMEOUT) {
                throw new SocketTimeoutException(e.getMessage());
            }
            return new SyntheticResponse(e.status());
        } catch (IllegalStateException e) {
            throw new IOException(e.getMessage(), e);
        }
        // LATENCY já dormiu em apply(); SLOW_BODY não se aplica à saída
        return execution.execute(request, body);
    }

    /** Resposta sintética (JSON problem) devolvida sem tocar a rede. */
    private static final class SyntheticResponse implements ClientHttpResponse {

        private final int status;
        private final HttpHeaders headers = new HttpHeaders();

        SyntheticResponse(int status) {
            this.status = status;
            headers.setContentType(MediaType.APPLICATION_JSON);
        }

        @Override public HttpStatusCode getStatusCode() { return HttpStatusCode.valueOf(status); }
        @Override public String getStatusText() { return "chaos"; }
        @Override public HttpHeaders getHeaders() { return headers; }
        @Override public InputStream getBody() { return new ByteArrayInputStream("{}".getBytes()); }
        @Override public void close() { }
    }
}
