package com.bankfake.common;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.context.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class BaggageMdcFilterTest {

    @Test
    void putsRequestIdAndUserIdInMdc() throws Exception {
        AtomicReference<String> requestIdInside = new AtomicReference<>();
        AtomicReference<String> userIdInside = new AtomicReference<>();

        MockFilterChain chain = new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
                requestIdInside.set(MDC.get("requestId"));
                userIdInside.set(MDC.get("userId"));
            }
        };

        Baggage baggage = Baggage.builder().put("requestId", "r1").put("userId", "u1").build();
        try (Scope ignored = baggage.makeCurrent()) {
            new BaggageMdcFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);
        }

        assertThat(requestIdInside.get()).isEqualTo("r1");
        assertThat(userIdInside.get()).isEqualTo("u1");
        assertThat(MDC.getCopyOfContextMap()).satisfiesAnyOf(
                m -> assertThat(m).isNull(),
                m -> assertThat(m).isEmpty());
    }

    /** Captura mensagem e MDC no instante do log (o MDC é limpo depois). */
    private static final class Capture extends AppenderBase<ILoggingEvent> {
        final List<String> messages = new ArrayList<>();
        final List<Map<String, String>> mdcs = new ArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            messages.add(event.getFormattedMessage());
            mdcs.add(new java.util.HashMap<>(event.getMDCPropertyMap()));
        }
    }

    private Capture runWith(String method, String uri, int status) throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(BaggageMdcFilter.class);
        Capture capture = new Capture();
        capture.setContext(logger.getLoggerContext());
        capture.start();
        logger.addAppender(capture);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
            MockHttpServletResponse response = new MockHttpServletResponse();
            response.setStatus(status);
            Baggage baggage = Baggage.builder().put("requestId", "r1").put("userId", "u1").build();
            try (Scope ignored = baggage.makeCurrent()) {
                new BaggageMdcFilter().doFilter(request, response, new MockFilterChain());
            }
        } finally {
            logger.detachAppender(capture);
        }
        return capture;
    }

    @Test
    void logsOneInfoLinePerRequestWithMdc() throws Exception {
        Capture capture = runWith("POST", "/transfers", 201);

        assertThat(capture.messages).containsExactly("request method=POST uri=/transfers status=201");
        assertThat(capture.mdcs.get(0)).containsEntry("requestId", "r1").containsEntry("userId", "u1");
    }

    @Test
    void doesNotLogActuatorRequests() throws Exception {
        assertThat(runWith("GET", "/actuator/health", 200).messages).isEmpty();
        assertThat(runWith("GET", "/actuator/prometheus", 200).messages).isEmpty();
    }
}
