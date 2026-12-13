package com.bankfake.chaos.jvm;

import com.bankfake.chaos.ChaosPaths;
import com.bankfake.chaos.JvmFault;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Esgotamento de threads: enquanto ativo, cada GET cujo caminho normalizado casa com {@code route} (padrão Ant,
 * padrão {@code /accounts/*}) dorme {@code sleepMs} ms prendendo a thread do Tomcat. É um filtro e um {@link JvmFault}.
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 40)
public class ThreadExhaustionFault extends OncePerRequestFilter implements JvmFault {

    static final String DEFAULT_ROUTE = "/accounts/*";
    static final long DEFAULT_SLEEP_MS = 5000;
    static final long MAX_SLEEP_MS = 60_000;
    static final int RESERVED_THREADS = 2;
    private static final long SLICE_MS = 50;

    private final AntPathMatcher matcher = new AntPathMatcher();
    private final Semaphore sleepers;
    private volatile Settings settings;

    /**
     * @param maxThreads tamanho do pool de threads do servidor ({@code server.tomcat.threads.max}); no máximo
     *                   {@code maxThreads - 2} requisições dormem ao mesmo tempo, o resto passa direto, para que a
     *                   correção ({@code DELETE /chaos/...}) e o actuator sempre achem thread.
     */
    public ThreadExhaustionFault(int maxThreads) {
        this.sleepers = new Semaphore(Math.max(1, maxThreads - RESERVED_THREADS));
    }

    private record Settings(String route, long sleepMs) {
    }

    @Override
    public String kind() {
        return "thread-exhaustion";
    }

    @Override
    public synchronized void start(Map<String, String> params) {
        if (settings != null) {
            return; // já ativa: mantém os parâmetros originais
        }
        long sleepMs = Math.min(MAX_SLEEP_MS, Math.max(0, Params.number(params, "sleepMs", DEFAULT_SLEEP_MS)));
        settings = new Settings(Params.text(params, "route", DEFAULT_ROUTE), sleepMs);
    }

    @Override
    public synchronized void stop() {
        settings = null;
    }

    @Override
    public boolean active() {
        return settings != null;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return settings == null || !"GET".equals(request.getMethod()) || ChaosPaths.isChaos(request)
                || ChaosPaths.isActuator(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Settings current = settings;
        if (current != null && matcher.match(current.route(), ChaosPaths.normalized(request))) {
            if (sleepers.tryAcquire()) {
                try {
                    sleep(current);
                } finally {
                    sleepers.release();
                }
            }
        }
        chain.doFilter(request, response);
    }

    /** Dorme em fatias para que o {@code stop} libere as requisições presas. */
    private void sleep(Settings current) {
        long deadline = System.nanoTime() + current.sleepMs() * 1_000_000L;
        try {
            while (settings == current) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0) {
                    return;
                }
                Thread.sleep(Math.min(SLICE_MS, remainingMs));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
