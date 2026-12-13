package com.bankfake.chaos;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/** Exige {@code X-Chaos-Token} em {@code /chaos/**}. Token em branco no servidor rejeita tudo (nunca abre). */
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ChaosTokenFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Chaos-Token";

    private final String token;

    public ChaosTokenFilter(String token) {
        this.token = token == null ? "" : token;
    }

    static boolean isChaosPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && (uri.equals("/chaos") || uri.startsWith("/chaos/"));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isChaosPath(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String given = request.getHeader(HEADER);
        if (token.isBlank() || given == null || !MessageDigest.isEqual(
                given.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            ProblemResponses.write(response, 401, "Não autorizado", "Token de caos ausente ou inválido");
            return;
        }
        chain.doFilter(request, response);
    }
}
