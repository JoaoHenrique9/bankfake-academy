package com.bankfake.chaos.jvm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ThreadExhaustionFaultTest {

    private final ThreadExhaustionFault fault = new ThreadExhaustionFault();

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
}
