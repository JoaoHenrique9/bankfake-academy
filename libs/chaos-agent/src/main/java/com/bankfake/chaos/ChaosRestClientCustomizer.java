package com.bankfake.chaos;

import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.web.client.RestClient;

/** Instala o {@link OutboundChaosInterceptor} em todo {@code RestClient.Builder} gerenciado pelo Spring. */
public class ChaosRestClientCustomizer implements RestClientCustomizer {

    private final OutboundChaosInterceptor interceptor;

    public ChaosRestClientCustomizer(OutboundChaosInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    @Override
    public void customize(RestClient.Builder builder) {
        builder.requestInterceptor(interceptor);
    }
}
