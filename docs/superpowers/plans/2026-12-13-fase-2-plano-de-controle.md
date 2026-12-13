# BankFake — Fase 2: Plano de Controle — Plano de Implementação

> **Para agentes:** SUB-SKILL OBRIGATÓRIA: usar superpowers:subagent-driven-development (ou superpowers:executing-plans) para executar este plano tarefa por tarefa. Os passos usam checkbox (`- [ ]`).

**Objetivo:** Injetar e corrigir, de verdade, as 22 falhas do catálogo (container, rede e JVM), com recuperação verificada, operadas pelas telas Sandbox e Chaos Center.

**Arquitetura:** Uma biblioteca `chaos-agent` (auto-configuração Spring, só serviços servlet) expõe `/chaos/*` em cada serviço e aplica falhas por endpoint (filtro de entrada, interceptor do `RestClient` na saída) e falhas de JVM. Um serviço novo, `ops-control` (Spring Boot, SQLite), orquestra tudo: Docker Engine API pelo socket, API do Toxiproxy, containers Pumba de vida curta e os `/chaos` dos serviços. Depois de cada correção, ele espera a recuperação medida no Prometheus. A UI `ops-center` (React + Vite + TS, nginx) fala só com o ops-control, por REST e SSE.

**Stack:** Java 21, Spring Boot 3.5.16, Resilience4j 2.3.0, docker-java 3.x (transporte httpclient5), SQLite (xerial `sqlite-jdbc`) + Flyway, Spring Kafka (produtor de mensagens venenosas), Pumba, React 18, Vite, TypeScript, nginx-alpine.

**Spec:** `docs/superpowers/specs/2026-12-11-bankfake-incident-response-academy-design.md`, seções 4.2 a 4.4, 6.1 a 6.5 e 9 (só Sandbox e Chaos Center). O Load Generator (6.6), o Mission Control e a academia ficam para as Fases 3 e 4.

**Execução:** subagentes **Haiku** por padrão e **Sonnet** nas tarefas marcadas, como na Fase 1. A nuvem não alcança o Maven Central nem o Docker Hub, então cada lote termina com uma verificação na máquina do usuário (`mvn -B test` e `docker compose ...`), indicada no fim das tarefas.

## Restrições globais

- Tudo da Fase 1 continua valendo (JVM enxuta, Tomcat 40 threads **sem** virtual threads, Hikari 10, logs JSON, pt-BR no conteúdo, inglês no código, pacote base `com.bankfake`).
- **Orçamento de memória (soma de `mem_limit`):** full ≤ 5300 MiB, lite ≤ 3200 MiB. Hoje: full 4930, lite 2704. Novos: `ops-control` **320m**, `ops-center` **16m** → full 5266, lite 3040. Containers Pumba são efêmeros e ficam fora da soma (limite próprio de 32m cada).
- O `ops-control` **não** usa o Postgres da fintech: estado em SQLite num volume `ops-data`.
- O `ops-control` **não** é instrumentado nos dashboards de negócio: sem agente OTel, mas expõe `/actuator/prometheus` com prefixo `ops_` num job separado (`ops-control`), fora dos dashboards da fintech.
- O `/chaos/*` exige o header `X-Chaos-Token` igual a `CHAOS_TOKEN` (env, um valor por instalação gerado em `.env`). Sem o token ou com um token errado, a resposta é 401. O gateway **não** roteia `/chaos`.
- Os containers são localizados pelo rótulo `com.docker.compose.service=<nome>`, nunca pelo nome do container (que muda com o nome do projeto Compose).
- Cada falha do catálogo tem um teste "injeta → sinal aparece → corrige → recupera" (Task 12).
- Perfil lite: as falhas que dependem de Kafka, fraud, statement, notification ou external-bank-mock são recusadas com 409 `"requer perfil completo"` e aparecem bloqueadas na UI.
- Plataformas: Linux, macOS e Windows com WSL2. Se o Pumba não funcionar, Packet Loss e Network Delay ficam `available=false`.

## Contratos fixos

| Item | Valor |
|---|---|
| Portas no host (127.0.0.1) | ops-control **8090**, ops-center (UI) **8000** |
| Auth do chaos-agent | header `X-Chaos-Token`; env `CHAOS_TOKEN` em todos os serviços Java e no ops-control |
| API chaos-agent | `GET /chaos/state` → `ChaosState`; `PUT /chaos/rules/{id}` corpo `EndpointRule`; `DELETE /chaos/rules/{id}`; `POST /chaos/jvm/{kind}` corpo `Map<String,String>`; `DELETE /chaos/jvm/{kind}`; `DELETE /chaos` (reseta tudo). Todas as escritas são idempotentes (204). |
| `EndpointRule` | `record EndpointRule(String id, Direction direction /*INBOUND\|OUTBOUND*/, String method /*null = qualquer*/, String target /*INBOUND: padrão Ant da rota; OUTBOUND: nome do cliente: account\|fraud\|externalBank*/, RuleType type /*STATUS\|LATENCY\|TIMEOUT\|EXCEPTION\|SLOW_BODY*/, int percent /*0–100*/, int status, long latencyMs, long jitterMs, Instant expiresAt /*null = até desligar*/)` |
| `kind` de JVM | `memory-leak`, `cpu-spike`, `thread-exhaustion`, `connection-pool`, `deadlock`, `consumer-failure`, `consumer-lag`, `retry-storm` |
| API ops-control | `GET /api/faults/catalog` → `List<FaultDescriptor>`; `GET /api/faults/active` → `List<ActiveFault>`; `POST /api/faults` `{faultId, params, durationSeconds?}` → 201 `ActiveFault`; `DELETE /api/faults/{activeId}` → 202; `DELETE /api/faults` → 202 (todas); `POST /api/endpoint-rules` `{service, rule: EndpointRule, durationSeconds?}` → 201 `ActiveFault` (faultId `custom-endpoint`); `GET /api/events` → SSE |
| `FaultDescriptor` | `{id, name, description, layer /*CONTAINER\|NETWORK\|JVM\|ENDPOINT*/, minProfile /*lite\|full*/, available, unavailableReason, params: [{name, label, default}]}` |
| `ActiveFault` | `{id, faultId, params, startedAt, expiresAt, state /*ACTIVE\|CORRECTING\|RECOVERED\|RECOVERY_TIMEOUT\|FAILED*/, recovery: {checks: [{name, ok, value}]}}` |
| Eventos SSE | `fault.injected`, `fault.correcting`, `fault.recovered`, `fault.recovery_timeout`, `fault.failed`; `data` = `ActiveFault` em JSON |
| Recuperação verificada | sucesso quando, por 3 leituras seguidas a cada 5 s: containers do perfil `healthy`; razão de 5xx `sum(rate(http_server_requests_seconds_count{status=~"5.."}[1m])) / sum(rate(http_server_requests_seconds_count[1m]))` < 0,01 (ou sem tráfego); nenhum alerta `firing` com `familia="causa"`. Timeout 180 s → `RECOVERY_TIMEOUT`. |
| Toxiproxy | API `http://toxiproxy:8474`; proxies `postgres`, `redis`, `external-bank` (Kafka não passa pelo Toxiproxy) |
| Pumba | imagem `ghcr.io/alexei-led/pumba` com `--tc-image ghcr.io/alexei-led/pumba-alpine-nettools`; **confirmar tag e arm64/amd64 antes da Task 6** |

## Catálogo: o que cada falha faz (decisões que o design deixou abertas)

| faultId | Injeção | Correção | Parâmetros padrão | Perfil |
|---|---|---|---|---|
| `success` | `DELETE /api/faults` | — | — | lite |
| `http-500` | regra INBOUND STATUS 500 no transfer-service, `POST /transfers` | remove a regra | percent 30 | lite |
| `database-down` | Docker `stop` postgres | `start` | — | lite |
| `redis-down` | Docker `stop` redis | `start` | — | lite |
| `kafka-down` | Docker `stop` kafka | `start` | — | full |
| `high-latency` | regra INBOUND LATENCY no account-service, `GET /accounts/*` | remove | 1500 ms ± 300 ms, 100% | lite |
| `external-bank-timeout` | toxic `timeout` (0 = segura a conexão) em `external-bank` | remove o toxic | — | full |
| `fraud-service-down` | Docker `stop` fraud-service | `start` | — | full |
| `notification-failure` | `consumer-failure` no notification-service (o listener lança exceção) | `DELETE` do kind | — | full |
| `memory-leak` | `memory-leak` no account-service: retém 1 MiB a cada 200 ms | limpa a lista e chama `System.gc()`; se o container sofreu OOMKilled, nada a desfazer além de esperar o restart | 1 MiB / 200 ms | lite |
| `cpu-spike` | `cpu-spike` no transfer-service: N threads em laço ocupado | interrompe as threads | 2 threads | lite |
| `thread-exhaustion` | `thread-exhaustion` no account-service: cada requisição a `GET /accounts/*` dorme `sleepMs` | desliga | 5000 ms | lite |
| `retry-storm` | regra OUTBOUND STATUS 503 100% em `fraud` + `retry-storm` no transfer-service: `RetryRegistry.replace("fraud", ...)` com 10 tentativas e espera 0 | remove a regra e restaura a config original do retry | — | full |
| `dlq-growth` | o ops-control publica `count` mensagens com JSON inválido em `transfer-events` | nada a desfazer (a DLQ fica como prova); evento termina quando o consumidor volta a 0 erros/min | 50 | full |
| `consumer-lag` | `consumer-lag` no statement-service: `Thread.sleep(delayMs)` antes de processar | desliga | 2000 ms | full |
| `packet-loss` | Pumba `netem loss` no transfer-service | `docker rm -f` do container Pumba | 30%, `--duration` = duração da falha ou 10 min | full |
| `network-delay` | Pumba `netem delay` no transfer-service | idem | 500 ms ± 100 ms | full |
| `connection-pool` | `connection-pool` no account-service: abre 10 transações com `SELECT pg_sleep(holdSeconds)` | cancela as consultas (`Statement.cancel`) | holdSeconds 120 | lite |
| `circuit-breaker-open` | regra OUTBOUND STATUS 503 100% em `fraud` (sem mexer no retry) | remove a regra | — | full |
| `deadlock` | `deadlock` no account-service: duas threads em transações que travam as contas de caos A→B e B→A com 200 ms entre os locks, em laço | para o laço | contas `chaos-a`/`chaos-b` criadas no primeiro uso | lite |
| `slow-query` | **[decidido]** toxic `latency` de 800 ms no proxy `postgres` (sem remover índice: é reversível e não exige DDL) | remove o toxic | 800 ms | lite |
| `redis-timeout` | toxic `timeout` 1500 ms no proxy `redis` | remove o toxic | 1500 ms | lite |

Combinações (Chaos Center): duas falhas com o mesmo alvo e o mesmo mecanismo (por exemplo `circuit-breaker-open` e `retry-storm`, ambas regra OUTBOUND em `fraud`) → 409 `"conflita com <faultId> ativa"`.

## Foco de revisão

1. **O ops-control reinicia com falhas ativas:** no boot, toda `ActiveFault` em `ACTIVE`/`CORRECTING` no SQLite é revertida, então não fica toxic órfão nem container parado. Teste na Task 8.
2. **Injetar a mesma falha duas vezes** → 409 e um único `docker stop`. Teste na Task 5.
3. **A falha expira com a UI fechada:** o agendador reverte no `expiresAt` e emite `fault.recovered` ou `fault.recovery_timeout`. Teste na Task 8.
4. **A reversão encontra o alvo já mudado** (o container já subiu, o toxic já foi removido, o Pumba já terminou ou houve OOMKilled): a reversão é idempotente, sem exceção, e o estado vai para `RECOVERED` pela verificação. Testes nas Tasks 6 e 8.
5. **`/chaos` sem token ou com o token errado** → 401; `GET /api/chaos/...` pelo gateway → 404. Testes nas Tasks 1 e 4.

---

### Task 1: `chaos-agent` — módulo, segurança e falhas de entrada  *(Sonnet)*

**Files:**
- Create: `libs/chaos-agent/pom.xml`, `libs/chaos-agent/src/main/java/com/bankfake/chaos/{ChaosAutoConfiguration,ChaosProperties,ChaosTokenFilter,ChaosController,RuleRegistry,EndpointRule,Direction,RuleType,ChaosState,InboundChaosFilter,RuleDecision}.java`, `.../META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- Modify: `pom.xml` (pai: `<module>libs/chaos-agent</module>` logo depois do common)
- Test: `libs/chaos-agent/src/test/java/com/bankfake/chaos/{ChaosControllerTest,InboundChaosFilterTest,RuleRegistryTest}.java`

**Interfaces:**
- Produces: `RuleRegistry` (`put(EndpointRule)`, `remove(String id)`, `clear()`, `Optional<RuleDecision> match(Direction, String method, String target)`, `List<EndpointRule> all()`); `RuleDecision(EndpointRule rule)` com `apply()` lançando ou dormindo; `ChaosState(List<EndpointRule> rules, Map<String, Map<String,String>> jvm)`; interface `JvmFault { String kind(); void start(Map<String,String> params); void stop(); boolean active(); }`, que o `ChaosController` descobre como beans.
- A auto-configuração só ativa com `@ConditionalOnWebApplication(type = SERVLET)` e `bankfake.chaos.enabled=true` (padrão true).

- [ ] **Step 1: Testes que falham**
  - `ChaosControllerTest.rejectsMissingOrWrongToken`: `GET /chaos/state` sem header → 401; com `X-Chaos-Token: errado` → 401; com o token certo → 200 e `rules=[]`.
  - `InboundChaosFilterTest.statusRuleAppliesToPercentOfMatchingRequests`: regra `INBOUND, POST, /transfers, STATUS, percent=100, status=503` → `POST /transfers` 503 em `application/problem+json`; `GET /transfers/x` não é afetado.
  - `InboundChaosFilterTest.percentZeroNeverFires` e `percentIsApproximate`: com `percent=30` e `Random` semeado, 1000 chamadas → entre 250 e 350 falhas.
  - `InboundChaosFilterTest.latencyRuleDelaysWithinJitter`: `latencyMs=200, jitterMs=50` → duração medida entre 150 e 300 ms.
  - `InboundChaosFilterTest.chaosPathsAreNeverAffected`: uma regra `/**` não afeta `/chaos/*` nem `/actuator/*`.
  - `RuleRegistryTest.expiredRuleIsIgnoredAndPurged`: com `expiresAt` no passado, `match` retorna vazio.
  - `ChaosControllerTest.putIsIdempotent`: dois `PUT` com o mesmo id → um único item em `/chaos/state`.
- [ ] **Step 2:** `mvn -pl libs/chaos-agent test` → FAIL (classes inexistentes).
- [ ] **Step 3: Implementar.** `InboundChaosFilter` é um `OncePerRequestFilter` com ordem logo depois do `BaggageMdcFilter`. O `EXCEPTION` lança `IllegalStateException("chaos: falha injetada")`, que vira 500 pelo `ProblemHandler`. `TIMEOUT` dorme `latencyMs` (padrão 30 s) e devolve 504. `SLOW_BODY` escreve o corpo em pedaços de 64 bytes com `latencyMs/16` entre eles. Toda decisão aplicada gera um log WARN `chaos_rule_applied` (campos `ruleId`, `type`) e incrementa `bankfake.chaos.applied{rule,type}`. O `Random` é injetável para os testes.
- [ ] **Step 4:** `mvn -pl libs/chaos-agent test` → PASS.
- [ ] **Step 5: Commit** `feat(chaos-agent): token, regras de entrada e /chaos/state`.

### Task 2: `chaos-agent` — falhas de saída e retry storm  *(Sonnet)*

**Files:**
- Create: `libs/chaos-agent/src/main/java/com/bankfake/chaos/{OutboundChaosInterceptor,ChaosRestClientCustomizer,RetryStormFault}.java`
- Modify: `services/transfer-service/.../client/HttpClients.java` (o `build` recebe o nome lógico do cliente: `build(RestClient.Builder, String baseUrl, String clientName)`), `AccountClient`, `FraudClient`, `ExternalBankClient` (passam `account`, `fraud` e `externalBank`)
- Test: `libs/chaos-agent/src/test/java/com/bankfake/chaos/OutboundChaosInterceptorTest.java`, `services/transfer-service/src/test/java/com/bankfake/transfer/ChaosOutboundIT.java`

**Interfaces:**
- Consumes: `RuleRegistry.match(OUTBOUND, method, clientName)` (Task 1).
- Produces: o header de requisição interno `X-Chaos-Client: <clientName>`, que o `HttpClients` define e o interceptor lê e remove antes de enviar. `RetryStormFault implements JvmFault`, com kind `retry-storm`, ativo só se houver um bean `RetryRegistry`.

- [ ] **Step 1: Testes que falham**
  - `OutboundChaosInterceptorTest.statusRuleReturnsSyntheticResponseWithoutCallingServer`: uma regra `OUTBOUND, fraud, STATUS 503` → o `RestClient` recebe `HttpServerErrorException` 503 e o WireMock recebe 0 chamadas.
  - `OutboundChaosInterceptorTest.timeoutRuleThrowsResourceAccessException`.
  - `ChaosOutboundIT.circuitOpensAfterFraudFailures`: com a regra 503 100% em `fraud` e 15 transferências, o estado do circuit breaker `fraud` fica `OPEN` e as transferências terminam `FAILED` sem débito (o WireMock do account recebe 0 `debit`).
  - `ChaosOutboundIT.retryStormMultipliesFraudCalls`: com a regra 503 e `retry-storm` ativo, 1 transferência → 10 tentativas registradas por `resilience4j_retry_calls`; depois do `stop`, volta a 3.
- [ ] **Step 2:** rodar → FAIL.
- [ ] **Step 3: Implementar.** O `RetryStormFault.start` guarda o `RetryConfig` atual de `fraud` e faz `retryRegistry.replace("fraud", Retry.of("fraud", RetryConfig.custom().maxAttempts(10).waitDuration(Duration.ZERO).build()))`. O `stop` restaura a config guardada. **Verificar no Step 4** que o aspecto do `@Retry` relê o registro a cada chamada. Se não reler, trocar a anotação do `FraudClient` por `Retry.decorateSupplier(retryRegistry.retry("fraud"), ...)` e registrar a mudança.
- [ ] **Step 4:** `mvn -pl libs/chaos-agent,services/transfer-service -am test` → PASS.
- [ ] **Step 5: Commit** `feat(chaos-agent): falhas de saída no RestClient e retry storm`.

### Task 3: `chaos-agent` — falhas de JVM, banco e consumidor  *(Sonnet)*

**Files:**
- Create em `libs/chaos-agent/src/main/java/com/bankfake/chaos/jvm/`: `MemoryLeakFault`, `CpuSpikeFault`, `ThreadExhaustionFault` (é um filtro e um `JvmFault`: dorme em `GET /accounts/*` enquanto ativo), `ConnectionPoolFault` (`@ConditionalOnBean(DataSource)`), `DeadlockFault` (`@ConditionalOnProperty("bankfake.chaos.deadlock.table")`), `ConsumerFailureFault` e `ConsumerLagFault` (`@ConditionalOnClass(KafkaListenerEndpointRegistry)`), mais `ConsumerChaos` (um `RecordInterceptor` que consulta os dois).
- Modify: `services/account-service/src/main/resources/application.yml` (`bankfake.chaos.deadlock.table: account.accounts`); `services/statement-service` e `services/notification-service` (registram o `ConsumerChaos` na `ConcurrentKafkaListenerContainerFactory`)
- Test: `libs/chaos-agent/src/test/java/com/bankfake/chaos/jvm/*Test.java`, `services/account-service/src/test/java/com/bankfake/account/ChaosDbIT.java` (Testcontainers Postgres)

**Interfaces:**
- Produces: os kinds da tabela de contratos. O `start` com o kind já ativo é um no-op. O `stop` com o kind inativo é um no-op.

- [ ] **Step 1: Testes que falham**
  - `MemoryLeakFaultTest.retainsAndReleases`: depois de 1 s, `retainedBytes() >= 4 MiB`; depois do `stop`, `retainedBytes() == 0`.
  - `CpuSpikeFaultTest.startsAndInterruptsThreads`: o `threads=2` cria 2 threads `chaos-cpu-*`; o `stop` faz todas terminarem em até 1 s.
  - `ThreadExhaustionFaultTest.sleepsOnlyMatchingRoute`.
  - `ChaosDbIT.connectionPoolExhaustsHikari`: com o fault ativo, `hikaricp_connections_pending > 0` sob uma requisição concorrente e `GET /accounts/{id}` dá 500 em ≤ 31 s (connection-timeout do Hikari); depois do `stop`, 200 em ≤ 2 s.
  - `ChaosDbIT.deadlockProducesSqlState40P01`: em 10 s, os logs têm ≥ 1 `40P01`, e o contador `bankfake.chaos.deadlocks` passa de 0.
  - `ConsumerChaosTest.failureThrowsAndLagSleeps`.
- [ ] **Step 2:** rodar → FAIL.
- [ ] **Step 3: Implementar.** O `DeadlockFault` cria as contas `chaos-a` e `chaos-b` com `INSERT ... ON CONFLICT DO NOTHING`, usa `TransactionTemplate` e `SELECT ... FOR UPDATE` direto por `JdbcTemplate` e roda em 2 threads virtuais (fora do Tomcat, então pode). O `ConnectionPoolFault` guarda os `Statement` para cancelá-los no `stop`.
- [ ] **Step 4:** `mvn -pl libs/chaos-agent,services/account-service -am test` → PASS.
- [ ] **Step 5: Commit** `feat(chaos-agent): memória, CPU, threads, pool, deadlock e consumidor`.

### Task 4: Ligar o `chaos-agent` nos serviços e no Compose  *(Haiku)*

**Files:**
- Modify: o `pom.xml` de account, transfer, fraud, statement e notification (dependência `chaos-agent`); `docker-compose.yml` (`CHAOS_TOKEN: ${CHAOS_TOKEN}` nos 5 serviços); `.env` e `.env.lite` (`CHAOS_TOKEN=troque-este-valor` com um comentário); `README.md` (seção "Token do caos")
- Test: `services/api-gateway/src/test/java/com/bankfake/gateway/GatewayRoutingIT.java` (novo caso)

- O api-gateway (reativo) fica **sem** chaos-agent, decisão registrada no README. As falhas de entrada miram os serviços de trás.
- [ ] **Step 1:** um teste `GatewayRoutingIT.chaosIsNotRouted`: `POST /api/chaos/rules/x` → 404 e o upstream recebe 0 chamadas. Rodar → deve **passar** já (é uma guarda). Se falhar, corrigir as rotas.
- [ ] **Step 2:** adicionar as dependências e o env, e rodar `mvn -B test` → PASS.
- [ ] **Step 3: Commit** `build: chaos-agent nos serviços servlet e CHAOS_TOKEN no Compose`.

> **Verificação do usuário (lote 1):** `mvn -B test`, `docker compose --profile full up -d --build` e `curl -H "X-Chaos-Token: <token>" localhost:8081/chaos/state` → `{"rules":[],"jvm":{}}`.

### Task 5: `ops-control` — esqueleto, estado e API de falhas  *(Sonnet)*

**Files:**
- Create: `services/ops-control/pom.xml`, `.../com/bankfake/ops/OpsControlApplication.java`, `fault/{FaultHandler,FaultDescriptor,FaultParam,ActiveFault,FaultState,FaultService,FaultController,FaultConflictException,ProfileGuard}.java`, `store/{ActiveFaultEntity,ActiveFaultRepository}.java`, `events/{OpsEvents,EventController}.java`, `src/main/resources/{application.yml,db/migration/V1__active_faults.sql}`
- Modify: `pom.xml` pai (`<module>services/ops-control</module>`)
- Test: `services/ops-control/src/test/java/com/bankfake/ops/fault/FaultServiceTest.java`, `FaultControllerTest.java`

**Interfaces:**
- Produces: `interface FaultHandler { FaultDescriptor descriptor(); void inject(Map<String,String> params); void revert(Map<String,String> params); default Set<String> conflictKeys(Map<String,String> p) }`. `FaultService.inject(String faultId, Map<String,String> params, Integer durationSeconds): ActiveFault`, `FaultService.correct(String activeId)`, `FaultService.correctAll()`, `List<ActiveFault> active()`. `OpsEvents.publish(String type, ActiveFault)` alimenta o SSE (`SseEmitter`, um por cliente, heartbeat de 15 s).
- `bankfake.profile` (`lite|full`) decide o `ProfileGuard`.

- [ ] **Step 1: Testes que falham** (com `FaultHandler` falsos)
  - `FaultServiceTest.injectPersistsActiveAndEmitsEvent`.
  - `FaultServiceTest.sameFaultTwiceIs409AndInjectsOnce`.
  - `FaultServiceTest.conflictingKeysAre409` (`conflictKeys` em comum).
  - `FaultServiceTest.fullOnlyFaultInLiteIs409WithMessage` → `"requer perfil completo"`.
  - `FaultServiceTest.injectFailureMarksFailedAndRevertsBestEffort`.
  - `FaultControllerTest.catalogListsDescriptors` e `deleteReturns202`.
- [ ] **Step 2:** rodar → FAIL.
- [ ] **Step 3: Implementar.** Usar SQLite (`jdbc:sqlite:/data/ops.db`, `spring.jpa.database-platform=org.hibernate.community.dialect.SQLiteDialect` do `hibernate-community-dialects`) e Flyway. A correção (`correct`) roda num `ExecutorService` com 2 threads e muda o estado para `CORRECTING`. A recuperação entra na Task 8. Até lá, o `revert` concluído vira `RECOVERED`.
- [ ] **Step 4:** `mvn -pl services/ops-control test` → PASS.
- [ ] **Step 5: Commit** `feat(ops-control): API de falhas, estado em SQLite e SSE`.

### Task 6: `ops-control` — adaptadores (Docker, Toxiproxy, Pumba, chaos-agent, Kafka)  *(Sonnet)*

**Files:**
- Create em `services/ops-control/.../ops/adapter/`: `DockerGateway` (`stop`, `start`, `isHealthy`, `allHealthy(Set<String> services)`, `runPumba(List<String> args, Duration)`, `removePumba(String containerId)`, `pumbaAvailable()`), `ToxiproxyClient` (`addToxic(proxy, name, type, Map attrs)`, `removeToxic(proxy, name)`), `ChaosAgentClient` (`putRule(service, EndpointRule)`, `deleteRule`, `startJvm(service, kind, params)`, `stopJvm`, `reset(service)`), `PoisonPublisher` (`publish(int count)`)
- Test: `.../adapter/ToxiproxyClientIT.java` (Testcontainers `ToxiproxyContainer`), `DockerGatewayTest.java` (docker-java com `DockerClient` mockado), `ChaosAgentClientTest.java` (WireMock)

**Interfaces:**
- Produces: as assinaturas acima. Todo `remove*`, `stop`, `start` e `delete*` é **idempotente**: 404 ou "já parado" viram sucesso com log INFO. O mapa de URLs dos serviços vem de `ops.services.<nome>.url` (ex.: `http://account-service:8081`).

- [ ] **Step 1: Testes que falham**
  - `ToxiproxyClientIT.addAndRemoveLatency` e `removeMissingToxicIsNoop`.
  - `DockerGatewayTest.findsContainerByComposeServiceLabel`, `stopAlreadyStoppedIsNoop` e `startMissingContainerThrowsNotFound`.
  - `DockerGatewayTest.pumbaArgsForLoss`: `netem --duration 10m --tc-image ... loss --percent 30 <container>`.
  - `ChaosAgentClientTest.sendsTokenHeader` e `deleteMissingRuleIsNoop`.
- [ ] **Step 2:** rodar → FAIL.
- [ ] **Step 3: Implementar.** Docker via `unix:///var/run/docker.sock`. `pumbaAvailable()` roda, no boot, um Pumba `netem delay 1ms --duration 2s` contra o próprio ops-control. Se falhar, `available=false` com o motivo. O `PoisonPublisher` usa `KafkaTemplate<String,String>` com a chave `poison-<n>` e o valor `{"not":"a transfer event"`, que é JSON inválido de propósito.
- [ ] **Step 4:** `mvn -pl services/ops-control test` → PASS.
- [ ] **Step 5: Commit** `feat(ops-control): adaptadores Docker, Toxiproxy, Pumba, chaos-agent e Kafka`.

### Task 7: `ops-control` — as 22 falhas do catálogo  *(Sonnet)*

**Files:**
- Create em `services/ops-control/.../ops/fault/catalog/`: um `FaultHandler` por **mecanismo**, configurado pela tabela do catálogo: `ContainerStopFault` (database, redis, kafka, fraud), `ToxicFault` (external-bank-timeout, slow-query, redis-timeout), `EndpointRuleFault` (http-500, high-latency, circuit-breaker-open), `JvmKindFault` (notification-failure, memory-leak, cpu-spike, thread-exhaustion, connection-pool, deadlock, consumer-lag), `RetryStormFault`, `PumbaFault` (packet-loss, network-delay), `DlqGrowthFault`, `SuccessFault`, `CustomEndpointFault` (de `POST /api/endpoint-rules`), mais `CatalogConfig` (registra os 22 beans com os valores da tabela)
- Test: `.../catalog/CatalogTest.java`

- [ ] **Step 1: Testes que falham**
  - `CatalogTest.has22FaultsWithUniqueIdsInPortuguese`: os 22 ids da tabela existem e `name`/`description` não são vazios.
  - `CatalogTest.minProfileMatchesTable` (parametrizado com a coluna Perfil).
  - Um teste por mecanismo com adaptadores mockados, verificando a chamada exata da tabela, por exemplo `databaseDownStopsPostgres`, `slowQueryAdds800msLatencyToxicOnPostgres`, `retryStormPutsOutboundRuleAndStartsKind`, `circuitBreakerAndRetryStormConflict`, `packetLossRevertRemovesPumbaContainer`.
- [ ] **Step 2:** rodar → FAIL.
- [ ] **Step 3: Implementar.** Os textos em pt-BR vêm direto da tabela do design (seção 6.3).
- [ ] **Step 4:** `mvn -pl services/ops-control test` → PASS.
- [ ] **Step 5: Commit** `feat(ops-control): catálogo completo de falhas`.

### Task 8: `ops-control` — correção automática, recuperação verificada, expiração e boot  *(Sonnet)*

**Files:**
- Create: `.../ops/recovery/{RecoveryVerifier,RecoveryCheck,PrometheusClient}.java`, `.../ops/fault/{ExpiryScheduler,StartupReconciler}.java`
- Modify: `FaultService` (depois do `revert`, chama `RecoveryVerifier.await(activeFault)`)
- Test: `.../recovery/RecoveryVerifierTest.java` (WireMock como Prometheus, `DockerGateway` mockado), `.../fault/ExpiryAndStartupTest.java`

**Interfaces:**
- Produces: `RecoveryVerifier.await(ActiveFault, Duration timeout = 180s, Duration interval = 5s, int consecutive = 3): RecoveryResult(boolean ok, List<RecoveryCheck> checks)`. `RecoveryCheck(String name /*containers|error_rate|cause_alerts*/, boolean ok, String value)`.

- [ ] **Step 1: Testes que falham**
  - `RecoveryVerifierTest.recoveredAfterThreeGreenReadings` e `notRecoveredIfOneReadingRedResetsStreak`.
  - `RecoveryVerifierTest.noTrafficCountsAsOkForErrorRate` (o Prometheus devolve vetor vazio).
  - `RecoveryVerifierTest.timeoutYieldsRecoveryTimeoutState` (com um relógio falso).
  - `ExpiryAndStartupTest.expiredFaultIsCorrectedByScheduler` (verificação a cada 5 s).
  - `ExpiryAndStartupTest.startupRevertsLeftoverActiveFaults`: duas linhas `ACTIVE` no SQLite → `revert` chamado em ambas antes de a API aceitar requisições.
  - `ExpiryAndStartupTest.revertOnAlreadyRecoveredTargetStillEndsRecovered`.
- [ ] **Step 2:** rodar → FAIL.
- [ ] **Step 3: Implementar.** A consulta de 5xx e o filtro de alertas estão na tabela de contratos. Os containers verificados são os do perfil ativo (`ops.profile-services.lite|full`). Cada leitura publica `fault.correcting` com os `checks` parciais, para a UI mostrar o progresso.
- [ ] **Step 4:** `mvn -pl services/ops-control test` → PASS.
- [ ] **Step 5: Commit** `feat(ops-control): recuperação verificada, expiração e reconciliação no boot`.

### Task 9: `ops-control` no Compose, Dockerfile e Prometheus  *(Haiku)*

**Files:**
- Modify: `docker-compose.yml` (o serviço `ops-control` nos perfis `lite` e `full`, com `mem_limit: 320m`, a porta `127.0.0.1:8090:8090`, os volumes `/var/run/docker.sock:/var/run/docker.sock` e `ops-data:/data`, `BANKFAKE_PROFILE`, `CHAOS_TOKEN`, `depends_on` toxiproxy e prometheus, healthcheck em liveness; o volume `ops-data`; e os comentários de orçamento: full 5266, lite 3040), `infra/prometheus/prometheus.yml` (job `ops-control`), `docker/service.Dockerfile` (se precisar de ajuste para um serviço sem agente OTel: `OTEL_JAVAAGENT_ENABLED=false`), `README.md` (o aviso do socket do Docker: "o ops-control controla containers da sua máquina; use só em laboratório local")
- [ ] **Step 1:** `docker compose --profile full config -q` → sem saída (YAML válido). **Rodar na máquina do usuário.**
- [ ] **Step 2:** atualizar `scripts/measure-memory.sh` com os novos limites esperados.
- [ ] **Step 3: Commit** `build(compose): ops-control com socket do Docker e volume SQLite`.

> **Verificação do usuário (lote 2):** `mvn -B test`; `docker compose --profile full up -d --build`; `curl localhost:8090/api/faults/catalog | jq length` → 22; `curl -X POST localhost:8090/api/faults -H 'Content-Type: application/json' -d '{"faultId":"redis-down"}'` e depois `docker compose ps redis` → exited; `curl -X DELETE localhost:8090/api/faults` → o redis volta e chega o evento `fault.recovered`.

### Task 10: `ops-center` — esqueleto da UI  *(Haiku)*

**Files:**
- Create: `ui/ops-center/{package.json,vite.config.ts,tsconfig.json,index.html,Dockerfile,nginx.conf}`, `ui/ops-center/src/{main.tsx,App.tsx,api.ts,events.ts,types.ts,theme.css}`, `ui/ops-center/src/components/{Layout,StatusPill}.tsx`
- Modify: `docker-compose.yml` (`ops-center`: nginx-alpine, `mem_limit: 16m`, `127.0.0.1:8000:80`, perfis lite e full)
- Test: `ui/ops-center/src/api.test.ts` (Vitest)

**Interfaces:**
- Produces: `types.ts` espelha `FaultDescriptor`, `ActiveFault` e `EndpointRule` (os nomes dos campos exatamente como na tabela de contratos). `api.ts`: `getCatalog()`, `getActive()`, `inject(faultId, params, durationSeconds?)`, `correct(id)`, `correctAll()`, `createEndpointRule(service, rule, durationSeconds?)`. `events.ts`: `subscribe(onEvent: (type, ActiveFault) => void): () => void` com `EventSource` e reconexão.
- O nginx faz proxy de `/api/` para `http://ops-control:8090` (inclusive SSE: `proxy_buffering off`).
- Roteamento simples com hash (`#/sandbox`, `#/chaos`), sem biblioteca de rotas. Tema escuro e textos em pt-BR, com os nomes das telas em inglês.

- [ ] **Step 1:** um teste `api.test.ts` → `inject` faz `POST /api/faults` com o corpo esperado, e um 409 vira um `Error` com a mensagem do servidor. Rodar `npm test` → FAIL.
- [ ] **Step 2:** implementar e rodar `npm test` → PASS, `npm run build` → sem erros.
- [ ] **Step 3: Commit** `feat(ui): esqueleto do ops-center com API e SSE`.

### Task 11: Telas Sandbox e Chaos Center  *(Haiku)*

**Files:**
- Create: `ui/ops-center/src/pages/{Sandbox,ChaosCenter}.tsx`, `ui/ops-center/src/components/{FaultCard,EndpointRuleForm,ActiveFaultRow,RecoveryProgress}.tsx`
- Test: `ui/ops-center/src/pages/{Sandbox,ChaosCenter}.test.tsx` (Vitest + Testing Library)

- **Sandbox:** um card por falha do catálogo, agrupado por `layer`, com os parâmetros editáveis (valores padrão do descritor) e um botão "Injetar". Os indisponíveis ficam desabilitados com `unavailableReason` (por exemplo "requer perfil completo"). Abaixo, o formulário de falha por endpoint: serviço, direção, método, rota ou cliente, tipo, %, status, latência, jitter e duração.
- **Chaos Center:** uma seleção múltipla para injetar várias falhas de uma vez, a lista de falhas ativas (`ActiveFaultRow`, com o estado e a contagem regressiva do `expiresAt`), "Desligar" por linha e "Desligar todas". O `RecoveryProgress` mostra "Aplicando correção… → Sistema recuperado" com os `checks` vindos do SSE, ou o aviso de timeout.
- [ ] **Step 1: Testes que falham:** `Sandbox.test.tsx` → um card desabilitado mostra o motivo, e clicar em Injetar chama `inject` com os parâmetros editados. `ChaosCenter.test.tsx` → um evento `fault.recovered` muda a linha para "Sistema recuperado", e "Desligar todas" chama `correctAll`.
- [ ] **Step 2:** implementar e rodar `npm test` e `npm run build` → PASS.
- [ ] **Step 3: Commit** `feat(ui): Sandbox e Chaos Center`.

### Task 12: Teste E2E do catálogo (injeta → sinal → corrige → recupera)  *(Sonnet)*

**Files:**
- Create: `scripts/chaos-e2e.sh` (Bash, `curl`, `jq`; o mesmo estilo e as mesmas flags `DRY_RUN` do `smoke-e2e.sh`), `scripts/chaos-signals.json` (o sinal esperado por falha: consulta PromQL ou LogQL e o limiar)
- Modify: `scripts/test-scripts.sh` (cobre o `chaos-e2e.sh` em `DRY_RUN=1`), `Makefile` (alvo `chaos-e2e`)

- Para cada falha disponível no perfil: gerar tráfego de fundo (transferências e saldos em laço, 5 req/s), injetar pelo ops-control, esperar o sinal (até 120 s), corrigir, esperar `fault.recovered` (até 180 s) e imprimir `OK` ou `FAIL` com o tempo de cada etapa.
- Sinais (exemplos que o arquivo fixa): `database-down` → `up{job="postgres-exporter"}`, ou uma taxa de 5xx no account > 0,5; `deadlock` → LogQL `{service="account-service"} |= "40P01"`; `dlq-growth` → `increase(bankfake_dlq_total[2m]) > 0`; `circuit-breaker-open` → `resilience4j_circuitbreaker_state{name="fraud",state="open"} == 1`; `memory-leak` → `jvm_memory_used_bytes{area="heap"}` > 85% do máximo ou um restart do container.
- [ ] **Step 1:** `scripts/test-scripts.sh` → PASS em DRY_RUN.
- [ ] **Step 2:** **Na máquina do usuário:** `scripts/chaos-e2e.sh full` → 22 `OK`; `scripts/chaos-e2e.sh lite` → `OK` nas falhas lite e `SKIP` nas outras.
- [ ] **Step 3: Commit** `test: E2E do catálogo de falhas`.

### Task 13: Documentação e medição  *(Haiku)*

**Files:**
- Modify: `README.md` (seções Fase 2: como abrir o ops-center em `localhost:8000`, o token, a tabela do catálogo resumida, o aviso de segurança do socket, o `chaos-e2e`), o design (marcar os itens desta fase como entregues e registrar as decisões novas: gateway sem chaos-agent, slow-query por toxic, faultIds), e `scripts/measure-memory.sh` (rodar e preencher a tabela "a medir" com os dois perfis)
- [ ] **Step 1:** **Na máquina do usuário:** `scripts/measure-memory.sh full` e `lite` → somas dentro de 5300 e 3200 MiB.
- [ ] **Step 2: Commit** `docs: Fase 2 no README e no design`.

> **Verificação final do usuário (lote 3):** `make chaos-e2e`; abrir `localhost:8000`, injetar `database-down` pelo Sandbox, desligar pelo Chaos Center e ver "Sistema recuperado".
