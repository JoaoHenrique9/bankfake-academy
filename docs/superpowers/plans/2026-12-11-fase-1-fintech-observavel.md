# BankFake — Fase 1: Fintech Observável — Plano de Implementação

> **Para agentes:** SUB-SKILL OBRIGATÓRIA: usar superpowers:subagent-driven-development para executar este plano tarefa por tarefa. Os passos usam checkbox (`- [ ]`).

**Objetivo:** Subir, com `docker compose up`, a fintech de seis serviços Java totalmente instrumentada (métricas, logs JSON, traces) com dashboards, alertas e Swagger, dentro do orçamento de memória.

**Arquitetura:** Maven multi-módulo (Java 21, Spring Boot 3). O transfer-service orquestra account, fraud e o banco externo e publica eventos no Kafka; notification e statement consomem. O agente OpenTelemetry Java exporta traces e logs por OTLP ao Collector (Tempo e Loki). O Prometheus faz scrape do Micrometer. Postgres, Redis e o banco externo passam pelo Toxiproxy. O Grafana é provisionado como código.

**Stack:** Java 21, Spring Boot 3.x (último patch 3.5), Spring Cloud Gateway, Resilience4j, Flyway, springdoc-openapi, Micrometer, OpenTelemetry Java agent 2.x, Kafka (apache/kafka, KRaft), Postgres, Redis, Toxiproxy, WireMock, OTel Collector, Prometheus, Loki, Tempo, Grafana, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-11-bankfake-incident-response-academy-design.md` (seções 4 e 5). As fases 2 a 4 (ops-control, chaos-agent, UI, academia) têm planos próprios, escritos depois desta fase.

**Execução [decidido pelo usuário]:** subagentes **Haiku** por padrão. Tarefas marcadas **Sonnet** têm decisão técnica delicada. O código final é criado em `D:\projetos\bankfake-academy` (Tarefa 18).

## Restrições globais

- Java 21, Spring Boot 3, Docker Compose. Pacote base `com.bankfake`.
- Todo container tem `mem_limit`. Metas: serviço Spring ≤ 380 MB, Kafka ≤ 700 MB, Postgres+Redis+Toxiproxy ≤ 250 MB, stack de observabilidade ≤ 800 MB. **Total do perfil completo ≤ 5,3 GB; lite ≤ 3,2 GB.**
- JVM: `-Xmx256m -XX:+UseSerialGC -XX:MaxMetaspaceSize=128m -Xss512k`. Tomcat `server.tomcat.threads.max=40`, **sem virtual threads**. HikariCP `maximum-pool-size=10`. Habilitar `server.tomcat.mbeanregistry.enabled=true`.
- Perfis Compose: `full` (tudo) e `lite` (gateway, account, transfer, postgres, redis, toxiproxy, observabilidade). Com `bankfake.profile=lite` o transfer-service pula antifraude, banco externo e publicação de eventos.
- Logs JSON em stdout com os campos `timestamp, level, service, traceId, spanId, requestId, userId, message, exception`.
- `requestId` e `userId` nascem no gateway e viajam em baggage W3C.
- Todas as imagens de terceiros precisam ter build arm64 e amd64.
- Um Postgres, um schema por serviço (`account`, `transfer`, `fraud`, `statement`, `notification`), migrations Flyway.
- Idioma de conteúdo: pt-BR. Identificadores de código em inglês.

## Contratos fixos (usados por várias tarefas)

| Item | Valor |
|---|---|
| Portas no host | gateway 8080, account 8081, transfer 8082, fraud 8083, statement 8084, notification 8085, external-bank-mock 8086, Grafana 3000, Prometheus 9090, Loki 3100, Tempo 3200, Collector 4317/4318 |
| Toxiproxy (host interno → destino) | `toxiproxy:15432`→postgres:5432, `toxiproxy:16379`→redis:6379, `toxiproxy:18086`→external-bank-mock:8080, API em 8474 |
| Postgres | banco `bankfake`, usuário/senha `bankfake`; `currentSchema` por serviço |
| Kafka | tópico `transfer-events` (3 partições), DLQ `transfer-events.DLQ`; grupos `statement-service`, `notification-service` |
| Evento | `TransferEvent(String eventId, String type /*COMPLETED\|FAILED*/, String transferId, String fromAccountId, String toAccountId, BigDecimal amount, String currency /*BRL*/, Instant occurredAt)` em JSON |
| REST account | `POST /accounts` · `GET /accounts/{id}` · `POST /accounts/{id}/debit` · `POST /accounts/{id}/credit` (corpo `{"amount":..}`); 404 conta inexistente; 422 saldo insuficiente; 400 valor inválido |
| REST fraud | `POST /fraud/check` `{accountId, amount}` → `{score:int, decision:"APPROVE"\|"REVIEW"\|"DENY"}` |
| REST transfer | `POST /transfers` `{fromAccountId, toAccountId, amount, interbank:boolean}` → 201 `{transferId,status}`; `GET /transfers/{id}` |
| REST statement | `GET /statements/{accountId}` |
| REST notification | `GET /notifications?accountId=` |
| Banco externo | `POST /spi/payments` → 200 `{"status":"ACCEPTED"}` |
| Gateway | `/api/accounts/**`, `/api/transfers/**`, `/api/statements/**`, `/api/notifications/**` removem o prefixo `/api` e roteiam |
| Métricas próprias | `bankfake_transfers_total{outcome}`, `bankfake_dlq_total`, `bankfake_kafka_retries_total` |
| Alertas | rótulo `familia=sintoma\|causa` em toda regra |

## Decisões tomadas ao planejar (diferem ou detalham o design)

- **Kafka não passa pelo Toxiproxy** (os endereços anunciados do Kafka tornam o proxy frágil). "Kafka Down" usa Docker `stop`; atraso e perda de pacotes no Kafka ficam com o Pumba (fase 2). O design dizia que o Toxiproxy cobria o Kafka; atualizar o design na fase 2.
- Débito e crédito são chamadas separadas ao account-service (transações separadas). Falha no crédito dispara um crédito compensatório ao débito. Retry só nas chamadas a fraud e ao banco externo, nunca em débito/crédito.
- O gateway monta o header `baggage: requestId=<id>,userId=<id>` manualmente; os serviços leem via API de baggage do OpenTelemetry. A Tarefa 9 verifica que chega.

## Foco de revisão (entradas que a spec não cobre e que mais provavelmente quebram)

1. Valor ≤ 0, nulo ou com mais de 2 casas decimais → 400 (não 500). Testado nas Tarefas 3 e 6.
2. Transferência com `fromAccountId == toAccountId` → 422. Tarefa 6.
3. Conta de origem ou destino inexistente → 404 (não 500, sem evento). Tarefa 6.
4. Mensagem malformada ("venenosa") no tópico → vai para a DLQ sem travar a partição. Tarefa 8.
5. Falha no crédito depois do débito → crédito compensatório e `TransferFailed`; saldo final igual ao inicial. Tarefa 6.

---

### Tarefa 1: Esqueleto do repositório  *(Haiku)*

**Arquivos:** Criar `pom.xml` (pai, módulos `libs/bankfake-common`, `services/*`), `.gitignore`, `README.md`, `Makefile` (`up`, `up-lite`, `down`, `test`, `smoke`), `.env`.

**Interfaces:** Produz o POM pai com Java 21, BOM do Spring Boot e do Spring Cloud, e `dependencyManagement` para springdoc, Resilience4j, Testcontainers. Os módulos filhos herdam dele.

- [ ] **Passo 1:** Criar o POM pai e um módulo vazio `libs/bankfake-common`. Registrar no README o requisito mínimo (8 GB, ≈6 GB para o Docker) e o perfil lite.
- [ ] **Passo 2:** Rodar `mvn -q -B validate`. Esperado: sucesso sem saída.
- [ ] **Passo 3:** Commit `chore: esqueleto maven multi-módulo`.

### Tarefa 2: Biblioteca comum `bankfake-common`  *(Sonnet)*

**Arquivos:** Criar `libs/bankfake-common/src/main/java/com/bankfake/common/` com `BaggageMdcFilter.java`, `CommonMetricsConfig.java`, `ProblemHandler.java`, `logback-spring.xml` (em resources), `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`. Teste: `.../BaggageMdcFilterTest.java`, `JsonLogFormatTest.java`.

**Interfaces:** Produz uma auto-configuração que todo serviço servlet recebe só de ter a dependência:
- `class BaggageMdcFilter extends OncePerRequestFilter`: lê `requestId` e `userId` do `io.opentelemetry.api.baggage.Baggage.current()` e os coloca no MDC (`requestId`, `userId`), limpando ao fim.
- `@Bean MeterRegistryCustomizer<MeterRegistry>`: tag comum `service=${spring.application.name}`.
- `@RestControllerAdvice ProblemHandler`: `MethodArgumentNotValidException`/`ConstraintViolationException` → 400, `NotFoundException` → 404, `BusinessRuleException` → 422, corpo `ProblemDetail`. Define também `NotFoundException` e `BusinessRuleException` (ambos `RuntimeException(String)`).
- `logback-spring.xml`: JSON em stdout com os campos obrigatórios (`service` vem de `spring.application.name`).

- [ ] **Passo 1:** Teste `BaggageMdcFilterTest.putsRequestIdAndUserIdInMdc`: com baggage `requestId=r1,userId=u1` ativo, dentro do `doFilter` o MDC tem `requestId=r1` e `userId=u1`; depois do filtro, MDC vazio.
- [ ] **Passo 2:** Teste `JsonLogFormatTest.emitsAllRequiredFields`: um log com exceção produz JSON com as chaves `timestamp, level, service, traceId, spanId, requestId, userId, message, exception`.
- [ ] **Passo 3:** Rodar `mvn -pl libs/bankfake-common test`. Esperado: FAIL (classes ausentes).
- [ ] **Passo 4:** Implementar os itens de Interfaces. O JSON usa o structured logging do Spring Boot ou o logstash-encoder, à escolha, desde que o teste passe.
- [ ] **Passo 5:** Rodar de novo. Esperado: PASS. Commit `feat(common): filtro de baggage, log JSON, tratamento de erros`.

### Tarefa 3: account-service  *(Haiku)*

**Arquivos:** Criar módulo `services/account-service` (`AccountApplication`, `AccountController`, `AccountService`, `AccountRepository`, migration `V1__accounts.sql`, `application.yml`). Testes: `AccountControllerIT` (Testcontainers Postgres e Redis).

**Interfaces:** Consome `bankfake-common`. Produz o REST account (tabela de contratos). Saldo em `NUMERIC(19,2)`; `debit` usa `SELECT ... FOR UPDATE`. `GET /accounts/{id}` usa cache Redis (`@Cacheable`, invalidado em debit/credit). Configurar `spring.application.name=account-service`, porta 8081, springdoc.

- [ ] **Passo 1:** Testes `AccountControllerIT`: `createsAccountAndReturnsBalance`, `debitBelowZeroReturns422`, `unknownAccountReturns404`, `negativeAmountReturns400`, `zeroAmountReturns400`, `threeDecimalsReturns400`, `concurrentDebitsNeverGoNegative` (20 débitos paralelos de 10,00 em conta de 100,00 → exatamente 10 sucessos, saldo 0,00), `openApiDocsAvailable` (`GET /v3/api-docs` → 200).
- [ ] **Passo 2:** Rodar `mvn -pl services/account-service test`. Esperado: FAIL.
- [ ] **Passo 3:** Implementar `AccountService.debit(UUID id, BigDecimal amount)`, `credit(...)`, `create(String ownerUserId, BigDecimal initial)`, `find(UUID)`; validação de valor (> 0, escala ≤ 2) via Bean Validation.
- [ ] **Passo 4:** Rodar de novo. Esperado: PASS. Commit `feat(account): contas, débito com lock, cache redis`.

### Tarefa 4: fraud-service  *(Haiku)*

**Arquivos:** Criar `services/fraud-service` (`FraudController`, `FraudRules`, migration `V1__fraud.sql` com `fraud_checks`). Teste: `FraudRulesTest`, `FraudControllerIT`.

**Interfaces:** Produz `POST /fraud/check`. Porta 8083. Regras: `amount > 10000.00` → DENY (score 90); mais de 5 verificações da mesma conta em 60 s (contador Redis `INCR` com TTL) → REVIEW (score 60); senão APPROVE (score 10). Grava cada verificação.

- [ ] **Passo 1:** Testes `FraudRulesTest`: `largeAmountDenied`, `sixthCheckInAMinuteIsReview`, `normalIsApproved`. `FraudControllerIT.invalidAmountReturns400`.
- [ ] **Passo 2:** Rodar `mvn -pl services/fraud-service test`. Esperado: FAIL.
- [ ] **Passo 3:** Implementar `FraudRules.evaluate(String accountId, BigDecimal amount) -> FraudResult(int score, Decision decision)`.
- [ ] **Passo 4:** Rodar de novo. Esperado: PASS. Commit `feat(fraud): regras de risco com contador redis`.

### Tarefa 5: external-bank-mock  *(Haiku)*

**Arquivos:** Criar `infra/external-bank-mock/mappings/payments.json`, `infra/external-bank-mock/Dockerfile` (imagem WireMock standalone, `-Xmx96m`).

**Interfaces:** Produz `POST /spi/payments` → 200 `{"status":"ACCEPTED"}` com atraso fixo de 80 ms (para a latência aparecer nos traces), e `GET /__admin/health` para o healthcheck.

- [ ] **Passo 1:** Escrever o mapeamento e o Dockerfile. Construir: `docker build -t bankfake/bank-mock infra/external-bank-mock`.
- [ ] **Passo 2:** Rodar o container e `curl -s -X POST localhost:8086/spi/payments`. Esperado: `{"status":"ACCEPTED"}`. Commit `feat(bank-mock): wiremock do banco externo`.

### Tarefa 6: transfer-service  *(Sonnet)*

**Arquivos:** Criar `services/transfer-service` (`TransferController`, `TransferOrchestrator`, `AccountClient`, `FraudClient`, `ExternalBankClient`, `TransferEventPublisher`, migration `V1__transfers.sql`, `application.yml`). Testes: `TransferOrchestratorTest` (clientes simulados), `TransferFlowIT` (WireMock para os clientes + Testcontainers Postgres/Kafka).

**Interfaces:** Consome os contratos REST de account, fraud e banco externo. Produz o REST transfer e publica `TransferEvent` em `transfer-events` (chave = `fromAccountId`). Cliente HTTP: `RestClient` com timeout de 2 s. `FraudClient` e `ExternalBankClient` têm `@Retry` (3 tentativas, backoff 100 ms) e `@CircuitBreaker` (Resilience4j); `AccountClient` não tem retry. Métrica `bankfake_transfers_total{outcome=completed|failed|denied}`. `bankfake.profile=lite` pula fraud, banco externo e publicação.

Fluxo de `TransferOrchestrator.execute(TransferRequest) -> TransferResult`: validar → verificar contas existem → fraud (`DENY` → status `DENIED`, evento `FAILED`) → se `interbank`, banco externo → débito → crédito (se falhar: crédito compensatório na origem, status `FAILED`, evento `FAILED`) → status `COMPLETED`, evento `COMPLETED`.

- [ ] **Passo 1:** Testes `TransferOrchestratorTest`: `completesAndPublishesCompletedEvent`, `deniedByFraudPublishesFailedAndDoesNotDebit`, `insufficientFundsReturns422AndPublishesNothing`, `sameAccountReturns422`, `unknownAccountReturns404NoEvent`, `amountZeroNegativeOrThreeDecimalsReturns400`, `creditFailureCompensatesAndBalanceUnchanged`, `fraudCallIsRetriedButDebitIsNot`, `liteProfileSkipsFraudBankAndKafka`.
- [ ] **Passo 2:** `TransferFlowIT.endToEndAgainstRealKafka`: cria duas contas (simuladas por WireMock), executa e consome o evento do tópico.
- [ ] **Passo 3:** Rodar `mvn -pl services/transfer-service test`. Esperado: FAIL.
- [ ] **Passo 4:** Implementar o orquestrador e os clientes conforme Interfaces. Retorno HTTP: `201` completa/negada; erros pelo `ProblemHandler`.
- [ ] **Passo 5:** Rodar de novo. Esperado: PASS. Commit `feat(transfer): orquestração com resilience4j e eventos kafka`.

### Tarefa 7: statement-service  *(Haiku)*

**Arquivos:** Criar `services/statement-service` (`StatementConsumer`, `StatementController`, migration `V1__statement.sql`). Teste: `StatementConsumerIT`.

**Interfaces:** Consome `transfer-events` (grupo `statement-service`); `GET /statements/{accountId}` lista lançamentos (débito na origem, crédito no destino) só para eventos `COMPLETED`. Porta 8084. Idempotente por `eventId` (chave única).

- [ ] **Passo 1:** Testes `StatementConsumerIT`: `completedEventCreatesDebitAndCreditEntries`, `failedEventCreatesNothing`, `duplicateEventIdIsIgnored`.
- [ ] **Passo 2:** Rodar `mvn -pl services/statement-service test`. Esperado: FAIL. Implementar e rodar de novo. Esperado: PASS. Commit `feat(statement): extrato a partir de eventos`.

### Tarefa 8: notification-service com retry e DLQ  *(Sonnet)*

**Arquivos:** Criar `services/notification-service` (`NotificationConsumer`, `KafkaErrorConfig`, `NotificationController`, migration `V1__notifications.sql`). Teste: `NotificationConsumerIT`.

**Interfaces:** Consome `transfer-events` (grupo `notification-service`). Persiste uma notificação por evento `COMPLETED`/`FAILED` e loga em JSON. `DefaultErrorHandler` com `ExponentialBackOff` (3 tentativas, 200 ms inicial) e `DeadLetterPublishingRecoverer` para `transfer-events.DLQ`. Cada tentativa extra incrementa `bankfake_kafka_retries_total`; cada envio à DLQ incrementa `bankfake_dlq_total`. Mensagem não-desserializável (`ErrorHandlingDeserializer`) vai direto para a DLQ.

- [ ] **Passo 1:** Testes `NotificationConsumerIT`: `completedEventPersistsNotification`, `processingFailureRetriesThreeTimesThenGoesToDlq`, `malformedJsonGoesToDlqWithoutBlockingNextMessage` (publica lixo e depois um evento válido; o válido é processado), `dlqMetricIncrements`.
- [ ] **Passo 2:** Rodar `mvn -pl services/notification-service test`. Esperado: FAIL. Implementar e rodar de novo. Esperado: PASS. Commit `feat(notification): consumidor com retry e dlq`.

### Tarefa 9: api-gateway  *(Sonnet)*

**Arquivos:** Criar `services/api-gateway` (Spring Cloud Gateway reativo: `RequestContextFilter`, `application.yml` com rotas). Teste: `RequestContextFilterTest`, `GatewayRoutingIT`.

**Interfaces:** `RequestContextFilter implements GlobalFilter`: usa `X-Request-Id` recebido ou gera UUID; `userId` vem de `X-User-Id` (padrão `anonymous`); acrescenta à requisição repassada os headers `X-Request-Id` e `baggage: requestId=<id>,userId=<id>`; devolve `X-Request-Id` na resposta. Rotas conforme contrato. Porta 8080. springdoc WebFlux agregando os Swaggers não é necessário: só o do próprio gateway.

- [ ] **Passo 1:** Testes: `generatesRequestIdWhenAbsent`, `keepsIncomingRequestId`, `defaultsUserIdToAnonymous`, `forwardsBaggageHeader`, `routesApiAccountsStrippingPrefix`.
- [ ] **Passo 2:** Rodar `mvn -pl services/api-gateway test`. Esperado: FAIL. Implementar e rodar de novo. Esperado: PASS. Commit `feat(gateway): rotas e contexto de requisição`.

### Tarefa 10: Imagem Docker dos serviços e JVM enxuta  *(Haiku)*

**Arquivos:** Criar `docker/service.Dockerfile` (multi-stage: Maven com camadas → runtime `eclipse-temurin:21-jre`, baixa `opentelemetry-javaagent.jar` fixando a versão por `ARG`), `docker/entrypoint.sh`.

**Interfaces:** Produz a imagem parametrizada por `ARG MODULE`. O entrypoint executa `java $JAVA_OPTS -javaagent:/otel/agent.jar -jar app.jar`. Variáveis OTel por serviço no Compose: `OTEL_SERVICE_NAME`, `OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318`, `OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf`, `OTEL_LOGS_EXPORTER=otlp`, `OTEL_METRICS_EXPORTER=none`, `OTEL_PROPAGATORS=tracecontext,baggage`.

- [ ] **Passo 1:** Construir uma imagem: `docker build -f docker/service.Dockerfile --build-arg MODULE=services/account-service -t bankfake/account-service .`. Esperado: sucesso.
- [ ] **Passo 2:** Commit `build: dockerfile multi-stage com agente otel`.

### Tarefa 11: Compose — infraestrutura de dados  *(Haiku)*

**Arquivos:** Criar `docker-compose.yml` (parte de dados), `infra/postgres/init.sql` (schemas, `pg_stat_statements`), `infra/toxiproxy/toxiproxy.json`.

**Interfaces:** Serviços `postgres`, `redis`, `kafka` (apache/kafka, KRaft, heap 512 MB, cria `transfer-events` e a DLQ), `toxiproxy` (`-config`, proxies do contrato). Healthchecks em todos. `mem_limit` conforme restrições. Kafka e `external-bank-mock` só no perfil `full`.

- [ ] **Passo 1:** `docker compose --profile full up -d postgres redis kafka toxiproxy external-bank-mock`.
- [ ] **Passo 2:** Verificar: `docker compose ps` com todos `healthy`; `curl localhost:8474/proxies` lista os 3 proxies. Commit `feat(infra): postgres, redis, kafka, toxiproxy`.

### Tarefa 12: Compose — serviços da aplicação  *(Haiku)*

**Arquivos:** Modificar `docker-compose.yml`.

**Interfaces:** Seis serviços buildados com `docker/service.Dockerfile`. Variáveis: JDBC `jdbc:postgresql://toxiproxy:15432/bankfake?currentSchema=<schema>`, Redis `toxiproxy:16379`, banco externo `http://toxiproxy:18086`, Kafka `kafka:9092`. `mem_limit: 380m`. Perfis: gateway, account, transfer em `lite` e `full`; fraud, statement, notification em `full`.

- [ ] **Passo 1:** `docker compose --profile full up -d --build`.
- [ ] **Passo 2:** Verificar: os 6 `/actuator/health` retornam `UP` e `curl -X POST localhost:8080/api/accounts -H 'Content-Type: application/json' -d '{"ownerUserId":"u1","initialBalance":100.00}'` retorna 201. Commit `feat(compose): serviços java com limites de memória`.

### Tarefa 13: Backend de observabilidade  *(Haiku)*

**Arquivos:** Criar `infra/otel-collector/config.yaml`, `infra/tempo/tempo.yaml`, `infra/loki/loki.yaml`, `infra/prometheus/prometheus.yml`; modificar `docker-compose.yml` (`otel-collector`, `tempo`, `loki`, `prometheus`, `postgres-exporter`, `redis-exporter`, `kafka-exporter`).

**Interfaces:** Collector: receivers OTLP (4317/4318); traces → Tempo (OTLP), logs → Loki (`otlphttp` para `/otlp`). Tempo com `metrics_generator` (service-graphs, span-metrics) fazendo `remote_write` para o Prometheus. Prometheus: retenção 24h, scrape a 15 s dos 6 `/actuator/prometheus`, dos exporters e do Tempo; `--web.enable-remote-write-receiver`. Loki: filesystem, retenção 24h.

- [ ] **Passo 1:** Subir tudo. Verificar `curl -s localhost:9090/api/v1/targets` com todos os alvos `up`.
- [ ] **Passo 2:** Gerar uma transferência pelo gateway e confirmar: o trace existe em `curl localhost:3200/api/traces/<traceId>`, e `curl -G localhost:3100/loki/api/v1/query_range --data-urlencode 'query={service_name="transfer-service"}'` retorna logs com o mesmo `traceId`. Commit `feat(obs): collector, tempo, loki, prometheus, exporters`.

### Tarefa 14: Grafana — datasources e dashboards Executivo, Aplicação e JVM  *(Haiku)*

**Arquivos:** Criar `infra/grafana/provisioning/datasources/datasources.yaml`, `.../dashboards/dashboards.yaml`, `infra/grafana/dashboards/{executivo,aplicacao,jvm}.json`; Grafana no Compose (acesso anônimo Editor).

**Interfaces:** Datasources Prometheus, Loki e Tempo com correlação trace→logs e trace→métricas. Painéis:
- **Executivo:** disponibilidade (`avg(up)`), TPS (`sum(rate(http_server_requests_seconds_count[1m]))`), taxa de sucesso e de erro (`outcome`), latência média.
- **Aplicação:** requests, p95 e p99 (`histogram_quantile` sobre `http_server_requests_seconds_bucket`), erros HTTP, **visão RED por `uri`**.
- **JVM:** heap, GC, threads, CPU, `tomcat_threads_busy`, Hikari por serviço.

- [ ] **Passo 1:** Escrever o `scripts/verify-dashboards.sh`: para cada dashboard provisionado, chama `GET /api/search`, abre o JSON e executa as consultas dos painéis contra o Prometheus. Esperado: nenhuma consulta com erro e ao menos um resultado por painel (com tráfego ativo).
- [ ] **Passo 2:** Criar os três dashboards; rodar o script. Esperado: PASS. Commit `feat(grafana): datasources e dashboards executivo, aplicação, jvm`.

### Tarefa 15: Grafana — dashboards Kafka, Banco, Logs e Tracing  *(Haiku)*

**Arquivos:** Criar `infra/grafana/dashboards/{kafka,banco,logs,tracing}.json`.

**Interfaces:**
- **Kafka:** `kafka_consumergroup_lag`, throughput (`rate(kafka_topic_partition_current_offset[1m])`), `bankfake_kafka_retries_total`, `bankfake_dlq_total` e offset de `transfer-events.DLQ`.
- **Banco:** conexões (`pg_stat_activity_count`), `hikaricp_connections_active/pending/max`, slow queries (`pg_stat_statements` via exporter).
- **Logs:** logs ao vivo (Loki), top exceptions (`topk` por campo `exception`), erros por serviço.
- **Tracing:** busca TraceQL, service graph, painel de traces.

- [ ] **Passo 1:** Criar os dashboards; rodar `scripts/verify-dashboards.sh`. Esperado: PASS para os 7 dashboards. Commit `feat(grafana): dashboards kafka, banco, logs, tracing`.

### Tarefa 16: Regras de alerta  *(Haiku)*

**Arquivos:** Criar `infra/prometheus/rules/symptom.yml`, `infra/prometheus/rules/cause.yml`; referenciar em `prometheus.yml`. Teste: `scripts/check-rules.sh` (`promtool check rules`).

**Interfaces:** Todas com rótulo `familia`.
- **Sintoma:** taxa de erro de `POST /transfers` > 5% por 2 min; p99 de `GET /accounts/{id}` acima de 1 s; notificações atrasadas (lag do grupo `notification-service` > 100).
- **Causa:** `up == 0`; circuit breaker aberto (`resilience4j_circuitbreaker_state{state="open"} == 1`); `hikaricp_connections_pending > 0` por 1 min; lag de consumer; aumento da DLQ; heap > 85%; CPU > 85%; `tomcat_threads_busy / tomcat_threads_config_max > 0.9`.

- [ ] **Passo 1:** Escrever as regras; rodar `scripts/check-rules.sh`. Esperado: `SUCCESS` para os dois arquivos.
- [ ] **Passo 2:** Parar o account-service (`docker compose stop account-service`) e conferir em `localhost:9090/api/v1/alerts` o alerta `up == 0` em `firing`; religar. Commit `feat(alerts): regras de sintoma e de causa`.

### Tarefa 17: Smoke E2E e orçamento de memória  *(Sonnet)*

**Arquivos:** Criar `scripts/smoke-e2e.sh`, `scripts/measure-memory.sh`.

**Interfaces:** `smoke-e2e.sh [full|lite]`: cria duas contas, faz transferência pelo gateway, lê o `X-Request-Id` e o `traceId`; verifica (1) trace completo no Tempo com spans de gateway, transfer, account e (no full) fraud, banco externo e consumidores; (2) logs no Loki com `traceId`, `requestId` e `userId` corretos nos serviços a jusante (prova do baggage); (3) métrica `bankfake_transfers_total` incrementada; (4) os 6 Swaggers respondem `/v3/api-docs`; (5) uma mensagem malformada publicada no Kafka chega à DLQ. `measure-memory.sh [full|lite]`: soma o uso de `docker stats` após 2 min com carga leve e falha se > 5,3 GB (full) ou > 3,2 GB (lite).

- [ ] **Passo 1:** Escrever os scripts. Rodar `make up && scripts/smoke-e2e.sh full`. Esperado: todas as verificações `OK`.
- [ ] **Passo 2:** `make down && make up-lite && scripts/smoke-e2e.sh lite`. Esperado: `OK` (sem as verificações de fraud/Kafka/Swagger ausentes).
- [ ] **Passo 3:** Rodar `scripts/measure-memory.sh` nos dois perfis; se estourar, ajustar `-Xmx` e `mem_limit` e registrar os valores medidos no README. Commit `test: smoke e2e e medição de memória`.

### Tarefa 18: Entrega em `D:\projetos`  *(Haiku)*

**Arquivos:** Criar `scripts/package.sh`.

**Interfaces:** `scripts/package.sh` gera `/mnt/user-data/outputs/bankfake-academy.tar.gz` (sem `target/`, `.git` incluso). O arquivo é gravado em `D:\projetos` com `device_commit_files` e extraído com `device_bash` (`tar -xzf` para `$HOME/mnt/projetos/bankfake-academy`).

- [ ] **Passo 1:** Gerar o pacote, gravar no `D:\projetos` e extrair. Verificar com `device_list_dir` que `D:\projetos\bankfake-academy\docker-compose.yml` existe e que `git -C ... log --oneline` mostra os commits.
- [ ] **Passo 2:** Informar ao usuário como subir: `cd D:\projetos\bankfake-academy && docker compose --profile full up --build`.
