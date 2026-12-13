package com.bankfake.transfer.client;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Fábrica de {@link RestClient} com timeout de conexão e leitura de 2 s. */
public final class HttpClients {

    public static final int TIMEOUT_MILLIS = 2000;

    private HttpClients() {
    }

    public static RestClient build(RestClient.Builder builder, String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(TIMEOUT_MILLIS);
        factory.setReadTimeout(TIMEOUT_MILLIS);
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }
}
