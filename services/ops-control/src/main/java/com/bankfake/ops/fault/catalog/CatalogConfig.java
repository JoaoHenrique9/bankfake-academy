package com.bankfake.ops.fault.catalog;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.Direction;
import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.adapter.PoisonPublisher;
import com.bankfake.ops.adapter.RuleType;
import com.bankfake.ops.adapter.ToxiproxyClient;
import com.bankfake.ops.fault.FaultDescriptor.Layer;
import com.bankfake.ops.fault.FaultDescriptor.Profile;
import com.bankfake.ops.fault.FaultParam;
import com.bankfake.ops.fault.FaultService;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registra as 22 falhas do catálogo: um handler por mecanismo, configurado pela tabela do plano.
 * {@code ops.catalog.enabled=false} (testes com handlers falsos) desliga o catálogo inteiro.
 */
@Configuration
@ConditionalOnProperty(name = "ops.catalog.enabled", havingValue = "true", matchIfMissing = true)
public class CatalogConfig {

    private static final String TRANSFER = "transfer-service";
    private static final String ACCOUNT = "account-service";

    private static FaultMeta meta(String id, String name, String description, Layer layer, Profile profile,
                                  FaultParam... params) {
        return new FaultMeta(id, name, description, layer, profile, List.of(params));
    }

    private static int intParam(Map<String, String> params, String name) {
        return Integer.parseInt(params.get(name).trim());
    }

    private static long longParam(Map<String, String> params, String name) {
        return Long.parseLong(params.get(name).trim());
    }

    // ---- sucesso ----

    @Bean
    SuccessFault successFault(ObjectProvider<FaultService> service) {
        return new SuccessFault(meta("success", "Sucesso",
                "Corrige todas as falhas ativas e deixa o tráfego voltar ao normal.",
                Layer.CONTAINER, Profile.lite), service);
    }

    // ---- containers parados (Docker stop) ----

    @Bean
    ContainerStopFault databaseDownFault(DockerGateway docker) {
        return new ContainerStopFault(meta("database-down", "Banco de dados fora do ar",
                "Para o container do Postgres: os serviços perdem o banco e as requisições começam a falhar.",
                Layer.CONTAINER, Profile.lite), docker, "postgres");
    }

    @Bean
    ContainerStopFault redisDownFault(DockerGateway docker) {
        return new ContainerStopFault(meta("redis-down", "Redis fora do ar",
                "Para o container do Redis: o cache e o controle de idempotência deixam de responder.",
                Layer.CONTAINER, Profile.lite), docker, "redis");
    }

    @Bean
    ContainerStopFault kafkaDownFault(DockerGateway docker) {
        return new ContainerStopFault(meta("kafka-down", "Kafka fora do ar",
                "Para o container do Kafka: os eventos de transferência não são publicados nem consumidos.",
                Layer.CONTAINER, Profile.full), docker, "kafka");
    }

    @Bean
    ContainerStopFault fraudServiceDownFault(DockerGateway docker) {
        return new ContainerStopFault(meta("fraud-service-down", "Serviço de fraude fora do ar",
                "Para o container do fraud-service: as transferências ficam sem análise de fraude.",
                Layer.CONTAINER, Profile.full), docker, "fraud-service");
    }

    // ---- toxics do Toxiproxy ----

    @Bean
    ToxicFault externalBankTimeoutFault(ToxiproxyClient toxiproxy) {
        return new ToxicFault(meta("external-bank-timeout", "Timeout no banco externo",
                "O Toxiproxy segura a conexão com o banco externo sem responder, até o cliente estourar o tempo.",
                Layer.NETWORK, Profile.full), toxiproxy, "external-bank", "timeout", p -> Map.of("timeout", 0));
    }

    @Bean
    ToxicFault slowQueryFault(ToxiproxyClient toxiproxy) {
        return new ToxicFault(meta("slow-query", "Consulta lenta",
                "O Toxiproxy adiciona latência ao tráfego do Postgres, e toda consulta fica mais lenta.",
                Layer.NETWORK, Profile.lite, new FaultParam("latencyMs", "Latência (ms)", "800")),
                toxiproxy, "postgres", "latency", p -> Map.of("latency", longParam(p, "latencyMs")));
    }

    @Bean
    ToxicFault redisTimeoutFault(ToxiproxyClient toxiproxy) {
        return new ToxicFault(meta("redis-timeout", "Timeout no Redis",
                "O Toxiproxy trava a conexão com o Redis por um tempo, até o cliente desistir.",
                Layer.NETWORK, Profile.lite, new FaultParam("timeoutMs", "Timeout (ms)", "1500")),
                toxiproxy, "redis", "timeout", p -> Map.of("timeout", longParam(p, "timeoutMs")));
    }

    // ---- regras de endpoint ----

    @Bean
    EndpointRuleFault http500Fault(ChaosAgentClient agent) {
        return new EndpointRuleFault(meta("http-500", "HTTP 500",
                "Faz o transfer-service responder 500 em uma parte das requisições de POST /transfers.",
                Layer.ENDPOINT, Profile.lite, new FaultParam("percent", "Percentual de erros (%)", "30")),
                agent, TRANSFER, p -> new EndpointRule(EndpointRuleFault.ruleId("http-500"), Direction.INBOUND,
                "POST", "/transfers", RuleType.STATUS, intParam(p, "percent"), 500, 0, 0, null));
    }

    @Bean
    EndpointRuleFault highLatencyFault(ChaosAgentClient agent) {
        return new EndpointRuleFault(meta("high-latency", "Latência alta",
                "Adiciona atraso às consultas de GET /accounts/* no account-service.",
                Layer.ENDPOINT, Profile.lite,
                new FaultParam("latencyMs", "Latência (ms)", "1500"),
                new FaultParam("jitterMs", "Variação (ms)", "300")),
                agent, ACCOUNT, p -> new EndpointRule(EndpointRuleFault.ruleId("high-latency"), Direction.INBOUND,
                "GET", "/accounts/*", RuleType.LATENCY, 100, 0, longParam(p, "latencyMs"),
                longParam(p, "jitterMs"), null));
    }

    @Bean
    EndpointRuleFault circuitBreakerOpenFault(ChaosAgentClient agent) {
        return new EndpointRuleFault(meta("circuit-breaker-open", "Circuit breaker aberto",
                "Faz toda chamada do transfer-service ao fraud-service falhar com 503, até o circuito abrir.",
                Layer.ENDPOINT, Profile.full),
                agent, TRANSFER, p -> RetryStormFault.fraudOutage(EndpointRuleFault.ruleId("circuit-breaker-open")));
    }

    // ---- falhas de JVM ----

    @Bean
    JvmKindFault notificationFailureFault(ChaosAgentClient agent) {
        return new JvmKindFault(meta("notification-failure", "Falha na notificação",
                "O consumidor do notification-service passa a lançar exceção: há novas tentativas e depois DLQ.",
                Layer.JVM, Profile.full), agent, "notification-service", "consumer-failure");
    }

    @Bean
    JvmKindFault memoryLeakFault(ChaosAgentClient agent) {
        return new JvmKindFault(meta("memory-leak", "Vazamento de memória",
                "O account-service retém memória sem liberar até o GC apertar ou o container ser morto por OOM.",
                Layer.JVM, Profile.lite,
                new FaultParam("chunkMb", "Bloco retido (MiB)", "1"),
                new FaultParam("intervalMs", "Intervalo (ms)", "200")), agent, ACCOUNT, "memory-leak");
    }

    @Bean
    JvmKindFault cpuSpikeFault(ChaosAgentClient agent) {
        return new JvmKindFault(meta("cpu-spike", "Pico de CPU",
                "O transfer-service ocupa todos os núcleos que enxerga com threads em laço de CPU (auto) ou o número pedido.",
                Layer.JVM, Profile.lite, new FaultParam("threads", "Threads (auto = um por núcleo)", "auto")), agent, TRANSFER, "cpu-spike");
    }

    @Bean
    JvmKindFault threadExhaustionFault(ChaosAgentClient agent) {
        return new JvmKindFault(meta("thread-exhaustion", "Esgotamento de threads",
                "Cada requisição a GET /accounts/* dorme e prende uma thread do Tomcat até o pool esgotar.",
                Layer.JVM, Profile.lite, new FaultParam("sleepMs", "Espera por requisição (ms)", "5000")),
                agent, ACCOUNT, "thread-exhaustion");
    }

    @Bean
    JvmKindFault connectionPoolFault(ChaosAgentClient agent) {
        return new JvmKindFault(meta("connection-pool", "Pool de conexões esgotado",
                "O account-service abre transações com pg_sleep que seguram conexões até o Hikari esgotar.",
                Layer.JVM, Profile.lite, new FaultParam("holdSeconds", "Tempo de retenção (s)", "120")),
                agent, ACCOUNT, "connection-pool");
    }

    @Bean
    JvmKindFault deadlockFault(ChaosAgentClient agent) {
        return new JvmKindFault(meta("deadlock", "Deadlock",
                "Duas threads travam as contas de caos A→B e B→A em ordem oposta, e o Postgres detecta o deadlock.",
                Layer.JVM, Profile.lite), agent, ACCOUNT, "deadlock");
    }

    @Bean
    JvmKindFault consumerLagFault(ChaosAgentClient agent) {
        return new JvmKindFault(meta("consumer-lag", "Atraso no consumidor",
                "O statement-service espera antes de processar cada mensagem, e o atraso do consumidor cresce.",
                Layer.JVM, Profile.full, new FaultParam("delayMs", "Atraso por mensagem (ms)", "2000")),
                agent, "statement-service", "consumer-lag");
    }

    @Bean
    RetryStormFault retryStormFault(ChaosAgentClient agent) {
        return new RetryStormFault(meta("retry-storm", "Tempestade de retentativas",
                "O fraud-service passa a falhar e o retry do transfer-service vira agressivo: 10 tentativas sem espera.",
                Layer.JVM, Profile.full), agent);
    }

    // ---- Kafka ----

    @Bean
    DlqGrowthFault dlqGrowthFault(PoisonPublisher publisher) {
        return new DlqGrowthFault(meta("dlq-growth", "Crescimento da DLQ",
                "Publica mensagens inválidas no tópico de transferências; o consumidor não as processa e as envia à DLQ.",
                Layer.JVM, Profile.full, new FaultParam("count", "Mensagens", "50")), publisher);
    }

    // ---- Pumba (tc netem) ----

    @Bean
    PumbaFault packetLossFault(DockerGateway docker) {
        return new PumbaFault(meta("packet-loss", "Perda de pacotes",
                "O Pumba descarta uma parte dos pacotes de rede do container do transfer-service.",
                Layer.NETWORK, Profile.full, new FaultParam("percent", "Perda (%)", "30")), docker,
                (p, target, d) -> docker.netemLossArgs(d, intParam(p, "percent"), target));
    }

    @Bean
    PumbaFault networkDelayFault(DockerGateway docker) {
        return new PumbaFault(meta("network-delay", "Atraso de rede",
                "O Pumba adiciona atraso e variação a todo o tráfego de rede do container do transfer-service.",
                Layer.NETWORK, Profile.full,
                new FaultParam("timeMs", "Atraso (ms)", "500"),
                new FaultParam("jitterMs", "Variação (ms)", "100")), docker,
                (p, target, d) -> docker.netemDelayArgs(d, longParam(p, "timeMs"),
                        longParam(p, "jitterMs"), target));
    }

    // ---- regra personalizada (fora do catálogo de 22) ----

    @Bean
    CustomEndpointFault customEndpointFault(ChaosAgentClient agent) {
        return new CustomEndpointFault(agent);
    }
}
