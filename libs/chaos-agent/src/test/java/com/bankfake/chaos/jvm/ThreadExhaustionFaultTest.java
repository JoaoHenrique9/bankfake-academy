package com.bankfake.chaos.jvm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ThreadExhaustionFaultTest {

    private final ThreadExhaustionFault fault = new ThreadExhaustionFault(200);

    private long elapsedMs(String method, String uri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        MockFilterChain chain = new MockFilterChain();
        long start = System.nanoTime();
        fault.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).as("a cadeia continua").isNotNull();
        return (System.nanoTime() - start) / 1_000_000;
    }

    @Test
    void sleepsOnlyMatchingRoute() throws Exception {
        assertThat(elapsedMs("GET", "/accounts/1")).as("inativa").isLessThan(300);

        fault.start(Map.of("sleepMs", "600"));
        assertThat(fault.active()).isTrue();
        assertThat(elapsedMs("GET", "/accounts/1")).isGreaterThanOrEqualTo(550);
        assertThat(elapsedMs("GET", "/accounts/1;jsessionid=x")).as("param ';' normalizado").isGreaterThanOrEqualTo(550);
        assertThat(elapsedMs("GET", "//accounts//1")).as("'//' normalizado").isGreaterThanOrEqualTo(550);

        assertThat(elapsedMs("POST", "/accounts/1")).as("método").isLessThan(300);
        assertThat(elapsedMs("GET", "/transfers/1")).as("rota").isLessThan(300);
        assertThat(elapsedMs("GET", "/accounts/1/debit")).as("'*' não cruza '/'").isLessThan(300);
        assertThat(elapsedMs("GET", "/actuator/health")).as("actuator").isLessThan(300);

        fault.stop();
        assertThat(fault.active()).isFalse();
        assertThat(elapsedMs("GET", "/accounts/1")).isLessThan(300);
    }

    @Test
    void customRouteAndStopReleasesSleepingRequest() throws Exception {
        fault.start(Map.of("route", "/transfers/*", "sleepMs", "30000"));
        assertThat(elapsedMs("GET", "/accounts/1")).isLessThan(300);

        Thread stopper = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            fault.stop();
        });
        stopper.start();
        assertThat(elapsedMs("GET", "/transfers/9")).as("o stop libera a requisição presa").isLessThan(5000);
        stopper.join();
    }

    @Test
    void startOnActiveFaultKeepsOriginalParams() throws Exception {
        fault.start(Map.of("route", "/transfers/*", "sleepMs", "600"));
        fault.start(Map.of("route", "/accounts/*", "sleepMs", "0"));
        assertThat(elapsedMs("GET", "/transfers/1")).as("params originais").isGreaterThanOrEqualTo(550);
        assertThat(elapsedMs("GET", "/accounts/1")).as("rota original").isLessThan(300);
    }

    @Test
    void sleepMsIsClamped() throws Exception {
        fault.start(Map.of("sleepMs", "9999999"));
        Thread stopper = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            fault.stop();
        });
        stopper.start();
        // o clamp (60 s) não é observável sem esperar; garante que o valor aceito não estoura e o stop libera
        assertThat(elapsedMs("GET", "/accounts/1")).isLessThan(5000);
        stopper.join();
        assertThat(ThreadExhaustionFault.MAX_SLEEP_MS).isEqualTo(60_000);
    }

    @Test
    void boundedSleepersLeaveRequestsAndStopFree() throws Exception {
        ThreadExhaustionFault small = new ThreadExhaustionFault(4); // 4 - 2 reservas = 2 dorminhocos
        small.start(Map.of("sleepMs", "5000"));

        List<CompletableFuture<Long>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> {
                try {
                    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/accounts/1");
                    request.setRequestURI("/accounts/1");
                    long start = System.nanoTime();
                    small.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
                    return (System.nanoTime() - start) / 1_000_000;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
            Thread.sleep(100); // ordem determinística: as duas primeiras pegam as permissões
        }
        Thread.sleep(300);
        assertThat(calls.stream().filter(CompletableFuture::isDone).count()).as("sem permissão passa direto").isEqualTo(2);

        long start = System.nanoTime();
        small.stop();
        assertThat((System.nanoTime() - start) / 1_000_000).as("stop responde com a falha ativa").isLessThan(300);
        for (CompletableFuture<Long> c : calls) {
            assertThat(c.get(3, java.util.concurrent.TimeUnit.SECONDS)).isLessThan(3000);
        }
    }
}
