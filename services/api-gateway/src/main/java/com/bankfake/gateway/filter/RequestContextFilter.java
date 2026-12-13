package com.bankfake.gateway.filter;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Propaga o contexto da requisição (requestId/userId) para os serviços via
 * {@code X-Request-Id} e {@code baggage} (W3C).
 *
 * <p>Logs: o MDC é preenchido apenas em torno da chamada de log (try/finally, na mesma thread),
 * evitando vazamento entre threads do Netty; o contexto Reactor também recebe os valores.
 */
@Component
public class RequestContextFilter implements GlobalFilter, Ordered {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String BAGGAGE_HEADER = "baggage";
    public static final String DEFAULT_USER = "anonymous";

    private static final Logger log = LoggerFactory.getLogger(RequestContextFilter.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest incoming = exchange.getRequest();

        String requestId = firstNonBlank(incoming.getHeaders().getFirst(REQUEST_ID_HEADER), UUID.randomUUID().toString());
        String userId = firstNonBlank(incoming.getHeaders().getFirst(USER_ID_HEADER), DEFAULT_USER);
        String baggage = mergeBaggage(incoming.getHeaders().getFirst(BAGGAGE_HEADER), requestId, userId);

        ServerHttpRequest request = incoming.mutate()
                .headers(h -> {
                    h.set(REQUEST_ID_HEADER, requestId);
                    h.set(BAGGAGE_HEADER, baggage);
                })
                .build();
        exchange.getResponse().getHeaders().set(REQUEST_ID_HEADER, requestId);

        String method = incoming.getMethod().name();
        String path = incoming.getURI().getRawPath();

        return chain.filter(exchange.mutate().request(request).build())
                .doFinally(signal -> logWithContext(requestId, userId,
                        "request method=" + method + " path=" + path
                                + " status=" + exchange.getResponse().getStatusCode()))
                .contextWrite(ctx -> ctx.put("requestId", requestId).put("userId", userId));
    }

    private static void logWithContext(String requestId, String userId, String message) {
        MDC.put("requestId", requestId);
        MDC.put("userId", userId);
        try {
            log.info(message);
        } finally {
            MDC.remove("requestId");
            MDC.remove("userId");
        }
    }

    public static String mergeBaggage(String existing, String requestId, String userId) {
        List<String> members = new ArrayList<>();
        if (StringUtils.hasText(existing)) {
            for (String member : existing.split(",")) {
                String trimmed = member.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String key = trimmed.split("[=;]", 2)[0].trim();
                if (!key.equals("requestId") && !key.equals("userId")) {
                    members.add(trimmed);
                }
            }
        }
        members.add("requestId=" + encode(requestId));
        members.add("userId=" + encode(userId));
        return String.join(",", members);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String firstNonBlank(String value, String fallback) {
        return StringUtils.hasText(value) ? value : fallback;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
