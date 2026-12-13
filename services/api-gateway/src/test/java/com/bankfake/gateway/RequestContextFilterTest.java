package com.bankfake.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.bankfake.gateway.filter.RequestContextFilter;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class RequestContextFilterTest {

    private final RequestContextFilter filter = new RequestContextFilter();

    private ServerWebExchange run(MockServerWebExchange exchange) {
        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();
        filter.filter(exchange, e -> {
            seen.set(e);
            return Mono.empty();
        }).block();
        return seen.get();
    }

    private ServerWebExchange run(MockServerHttpRequest.BaseBuilder<?> request) {
        return run(MockServerWebExchange.from(request));
    }

    @Test
    void generatesRequestIdWhenAbsent() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/accounts/1"));
        ServerWebExchange forwarded = run(exchange);

        String id = forwarded.getRequest().getHeaders().getFirst("X-Request-Id");
        assertThat(id).isNotBlank();
        assertThat(java.util.UUID.fromString(id)).isNotNull();
        assertThat(exchange.getResponse().getHeaders().getFirst("X-Request-Id")).isEqualTo(id);
    }

    @Test
    void keepsIncomingRequestId() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/accounts/1").header("X-Request-Id", "req-123"));
        ServerWebExchange forwarded = run(exchange);

        assertThat(forwarded.getRequest().getHeaders().getFirst("X-Request-Id")).isEqualTo("req-123");
        assertThat(exchange.getResponse().getHeaders().getFirst("X-Request-Id")).isEqualTo("req-123");
    }

    @Test
    void defaultsUserIdToAnonymous() {
        ServerWebExchange forwarded = run(MockServerHttpRequest.get("/api/accounts/1").header("X-Request-Id", "r1"));

        assertThat(forwarded.getRequest().getHeaders().getFirst("baggage"))
                .isEqualTo("requestId=r1,userId=anonymous");
    }

    @Test
    void forwardsBaggageHeader() {
        ServerWebExchange forwarded = run(MockServerHttpRequest.get("/api/accounts/1")
                .header("X-Request-Id", "r1")
                .header("X-User-Id", "maria silva")
                .header("baggage", "tenant=acme,userId=old"));

        assertThat(forwarded.getRequest().getHeaders().getFirst("baggage"))
                .isEqualTo("tenant=acme,requestId=r1,userId=maria%20silva");
    }
}
