package com.bankfake.transfer.client;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Fábrica de {@link RestClient} com timeout de conexão e leitura de 2 s. */
public final class HttpClients {

    public static final int TIMEOUT_MILLIS = 2000;

    private HttpClients() {
    }

    /** Header interno lido (e removido) pelo interceptor de caos para saber qual cliente está chamando. */
    static final String CHAOS_CLIENT_HEADER = "X-Chaos-Client";

    /** @param clientName nome lógico do cliente (account, fraud, externalBank), alvo das regras OUTBOUND */
    public static RestClient build(RestClient.Builder builder, String baseUrl, String clientName) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(TIMEOUT_MILLIS);
        factory.setReadTimeout(TIMEOUT_MILLIS);
        return builder.baseUrl(baseUrl).requestFactory(factory)
                .defaultHeader(CHAOS_CLIENT_HEADER, clientName).build();
    }
}
