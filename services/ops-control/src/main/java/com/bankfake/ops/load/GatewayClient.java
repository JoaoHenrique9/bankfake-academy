package com.bankfake.ops.load;

import com.bankfake.ops.adapter.AdapterException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Cliente da carga: fala com o api-gateway como um usuário de fora. Usa o HttpClient do JDK porque, no Java 21, o
 * HttpURLConnection prende a carrier thread de uma virtual thread enquanto espera a resposta.
 */
@Component
public class GatewayClient {

    static final String TIMEOUT = "timeout";
    static final String CONNECTION = "conexão";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration RESPONSE_TIMEOUT = Duration.ofMillis(LatencyHistogram.MAX_MS);

    /** @param target conta de destino, só nas transferências */
    public record Call(LoadOperation operation, String user, String account, String target) { }

    private final String baseUrl;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(CONNECT_TIMEOUT)
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .build();

    public GatewayClient(@Value("${ops.gateway.url:http://api-gateway:8080}") String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String createAccount(String owner, BigDecimal balance) throws InterruptedException {
        try {
            var response = http.send(post("/api/accounts", owner,
                    Map.of("ownerUserId", owner, "initialBalance", balance)), BodyHandlers.ofString());
            if (response.statusCode() != 201) {
                throw new AdapterException("criar conta pelo gateway respondeu " + response.statusCode());
            }
            return mapper.readTree(response.body()).path("id").asText();
        } catch (IOException e) {
            throw new AdapterException("o gateway não respondeu ao criar conta", e);
        }
    }

    /** Envia e devolve o código HTTP, {@link #TIMEOUT} ou {@link #CONNECTION}. */
    public String send(Call call) throws InterruptedException {
        try {
            return String.valueOf(http.send(request(call), BodyHandlers.discarding()).statusCode());
        } catch (HttpConnectTimeoutException e) {
            return CONNECTION;
        } catch (HttpTimeoutException e) {
            return TIMEOUT;
        } catch (IOException e) {
            return CONNECTION;
        }
    }

    private HttpRequest request(Call call) throws IOException {
        return switch (call.operation()) {
            case BALANCE -> get("/api/accounts/" + call.account(), call.user());
            case STATEMENT -> get("/api/statements/" + call.account() + "?size=20", call.user());
            case NOTIFICATION -> get("/api/notifications?size=20&accountId=" + call.account(), call.user());
            case TRANSFER, INTERBANK -> post("/api/transfers", call.user(), Map.of(
                    "fromAccountId", call.account(), "toAccountId", call.target(), "amount", new BigDecimal("1.00"),
                    "interbank", call.operation() == LoadOperation.INTERBANK));
        };
    }

    private HttpRequest get(String path, String user) {
        return builder(path, user).GET().build();
    }

    private HttpRequest post(String path, String user, Object body) throws IOException {
        return builder(path, user).header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
    }

    private HttpRequest.Builder builder(String path, String user) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(RESPONSE_TIMEOUT)
                .header("X-User-Id", user);
    }
}
