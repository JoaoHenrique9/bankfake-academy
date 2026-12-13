package com.bankfake.common;

import io.opentelemetry.api.baggage.Baggage;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Copia {@code requestId} e {@code userId} do baggage W3C corrente para o MDC,
 * para que apareçam em todos os logs da requisição. Limpa as chaves ao final.
 *
 * <p>Também emite UMA linha INFO por requisição (exceto {@code /actuator/**}), com o MDC ainda populado,
 * para que todo serviço deixe rastro de log da requisição (usado pelo smoke e pelos dashboards).
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class BaggageMdcFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(BaggageMdcFilter.class);

    static final String REQUEST_ID = "requestId";
    static final String USER_ID = "userId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Baggage baggage = Baggage.current();
        put(REQUEST_ID, baggage.getEntryValue(REQUEST_ID));
        put(USER_ID, baggage.getEntryValue(USER_ID));
        try {
            chain.doFilter(request, response);
        } finally {
            if (!isActuator(request)) {
                log.info("request method={} uri={} status={}", request.getMethod(), request.getRequestURI(),
                        response.getStatus());
            }
            MDC.remove(REQUEST_ID);
            MDC.remove(USER_ID);
        }
    }

    private static boolean isActuator(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && (uri.equals("/actuator") || uri.startsWith("/actuator/"));
    }

    private static void put(String key, String value) {
        if (value != null) {
            MDC.put(key, value);
        }
    }
}
