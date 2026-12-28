# BankFake — Fase 3: Operação — Plano de Implementação

> **Para agentes:** SUB-SKILL OBRIGATÓRIA: usar superpowers:executing-plans (ou superpowers:subagent-driven-development) para executar este plano tarefa por tarefa. Os passos usam checkbox (`- [ ]`).

**Objetivo:** Dar ao aluno a central de operação: ver a saúde da fintech (Mission Control), gerar carga controlada (Load Generator), abrir os Swaggers (Developer Portal) e chegar aos traces no Grafana (Trace Explorer).

**Arquitetura:** Tudo no `ops-control` e no `ops-center` existentes, sem container novo. O `ops-control` ganha três pacotes: `overview` (junta Docker, Prometheus e falhas ativas numa foto), `load` (motor de carga com virtual threads, contra o api-gateway) e `portal` (endereços públicos). A UI consulta a foto a cada 5 s e recebe a carga pelo SSE `/api/events`, que já existe.

**Stack:** a da Fase 2. Nenhuma dependência nova.

**Spec:** `docs/superpowers/specs/2026-12-11-bankfake-incident-response-academy-design.md`, seções 4.2 (Docker Stats), 5.4 (central de alertas), 5.6, 6.6, 9 e 10 (fase 3).

## Restrições globais

- Valem as da Fase 2: pt-BR no conteúdo, nomes de telas em inglês, inglês no código, `com.bankfake.ops`, portas só em `127.0.0.1`.
- Memória: a soma de `mem_limit` fica dentro do alvo (full 5298 de 5300, lite 3168 de 3200). O `ops-control` continua com 320m, com carga ligada.
- O `ops-control` continua fora das métricas da fintech.
- Falha real: a latência e a taxa de erro de base da carga são aplicadas pelo `chaos-agent` no serviço, nunca inventadas no gerador.
- Perfil lite: o que depende de fraud, statement, notification, Kafka ou banco externo aparece bloqueado com `requer perfil completo`.

## Decisões que o design deixou abertas

| Tema | Decisão |
|---|---|
| Só-sintomas (7.2a), Home e proxy do Grafana (7.4) | Fase 4: dependem de missão. Aqui o Mission Control é a tela inicial, e o Trace Explorer abre o Grafana pela URL pública `ops.portal.grafana-url`, que a Fase 4 troca pelo proxy. |
| Usuários simulados | Limite de requisições simultâneas e de `X-User-Id` distintos (`load-user-N`). Sem usuário livre, a requisição não sai e conta como `dropped`: a carga nunca acumula fila em memória. |
| Latência e erro de base | Regras INBOUND no `chaos-agent` das rotas do mix, com `expiresAt` = fim da carga (somem sozinhas se o ops-control cair). Ids `zz-load-1-error` e `zz-load-2-latency`: a ordem alfabética faz uma falha injetada ganhar da base. |
| Perfis de carga | `CONSTANT`: `rps`. `RAMP`: de `rps` a `peakRps` ao longo da duração. `BURST`: `rps`, com 10 s em `peakRps` a cada 30 s. |
| Erros de negócio | `businessErrorPercent` das requisições de saldo vira 404 (conta aleatória); das de transferência vira 422 (conta sem saldo). |
| Contas da carga | Criadas pelo gateway no início: até 20 com saldo e 1 zerada. Se não der, 502 e nada começa. |

## Contratos fixos

| Item | Valor |
|---|---|
| `GET /api/overview` | `Overview{profile, generatedAt, prometheusAvailable, dockerAvailable, components[], alerts[], incidents: ActiveFault[]}` |
| `Component` | `{id, name, status: UP\|DEGRADED\|DOWN\|UNKNOWN\|BLOCKED, reasons[], cpuPercent?, memoryMb?, memoryLimitMb?, rps?, errorRatio?, p99Ms?}`; nulo = sem dado |
| Componentes, nesta ordem | api-gateway, account-service, transfer-service, fraud-service, statement-service, notification-service, kafka, postgres, redis |
| Estado | BLOCKED: fora do perfil. UNKNOWN: Docker não respondeu. DOWN: container ausente, não `running` ou `unhealthy`. DEGRADED: `starting`, razão de 5xx > 5%, p99 > 1000 ms ou alerta `firing` do componente. Senão UP. |
| `Alert` | `{name, family, severity, state: pending\|firing, component?, summary, activeAt}`; no lite, sem os de `perfil=full`; `firing` primeiro |
| `POST /api/load` | corpo `LoadConfig` → 201 `LoadStatus`; já em execução → 409; inválido → 400; gateway fora → 502 |
| `LoadConfig` | `{pattern, rps 1–200, peakRps rps–300, users 1–200, durationSeconds 10–3600, mix: {balance, transfer, interbank, statement, notification: peso 0–100}, baseLatencyMs 0–5000, baseErrorPercent 0–50, businessErrorPercent 0–50}` |
| `GET /api/load` | `LoadStatus` da carga atual ou da última; 204 se nunca houve |
| `DELETE /api/load` | 202; idempotente |
| `LoadStatus` | `{id, state: STARTING\|RUNNING\|FINISHED\|STOPPED, config, startedAt, endsAt, totals{sent, dropped, byStatus{}, p50Ms, p95Ms, p99Ms}, series: Tick[]}` |
| `Tick` | `{second, targetRps, achievedRps, errorRps, inFlight, p50Ms?, p95Ms?, p99Ms?}`; percentis da janela dos últimos 5 s; `errorRps` = 5xx + falhas de rede; série com no máximo 300 pontos |
| `byStatus` | código HTTP, ou `timeout` / `conexão` |
| SSE `load.progress` | `LoadStatus` com `series` só do último ponto; em `/api/events` |
| `GET /api/portal` | `{profile, grafanaUrl, services: [{id, name, description, swaggerUrl, openApiUrl, available, unavailableReason}]}` |

## Foco de revisão

1. **Prometheus ou Docker fora do ar:** `/api/overview` responde 200 com o que tiver; não vira 500. Task 1.
2. **Serviço lento com carga ligada** (alvo de quase todas as falhas): requisições em voo nunca passam de `users`; o excesso é `dropped`. Task 2.
3. **Dois "Iniciar" ao mesmo tempo:** um 201 e um 409. Task 2.
4. **Parar durante a preparação ou com requisições presas:** termina em `STOPPED` sem esperar as requisições presas (na preparação, depois da conta que está sendo criada), e as regras de base são removidas. Task 2.
5. **Recarregar a página com a carga ligada:** o gráfico volta com a série, e o SSE continua dela. Task 4.

---

### Task 1: `ops-control` — visão de saúde e portal

**Files:**
- Create: `services/ops-control/src/main/java/com/bankfake/ops/overview/{Overview,OverviewService,OverviewController,ContainerStatsCache}.java`, `.../portal/{PortalProperties,PortalController}.java`
- Modify: `DockerGateway` (`Map<String, ContainerStatus> projectContainers()`, `Optional<ContainerUsage> usage(String containerId)`), `PrometheusClient` (`Map<String, Double> byService(String promql)`, `List<PromAlert> alerts()`), `ProfileGuard` (`runs(String service)`, `profile()`), `application.yml`
- Test: `overview/OverviewServiceTest`, `portal/PortalControllerTest`, casos novos em `DockerGatewayTest` e `PrometheusClientTest`

- `ContainerStatsCache`: a Docker Stats API leva ~1–2 s por container, então a foto usa o último valor e dispara a atualização em segundo plano quando ele tem mais de 5 s. Sem UI aberta, custo zero. A primeira foto vem sem CPU e memória.

- [x] **Step 1: Testes que falham**
  - `OverviewServiceTest`: `healthyStackIsAllUp`; `stoppedContainerIsDown` (motivo `container parado (exited)`); `highErrorRatioDegrades`; `slowP99Degrades`; `firingAlertDegradesItsComponent`; `pendingAlertDoesNotDegrade`; `liteBlocksFullOnlyComponentsAndHidesTheirAlerts`; `prometheusDownStillReportsContainers` (`prometheusAvailable=false`, nenhum alerta); `dockerDownIsUnknownNotError`.
  - `PrometheusClientTest`: `byServiceSkipsNaN`; `alertsParsesLabelsAndState`.
  - `DockerGatewayTest`: `projectContainersReadsStateAndHealth`; `usageComputesCpuAndSubtractsPageCache`.
  - `PortalControllerTest`: seis serviços no full; no lite, três com `requer perfil completo`.
- [x] **Step 2:** `mvn -pl services/ops-control -am test` → FAIL.
- [x] **Step 3:** implementar.
- [x] **Step 4:** o mesmo comando → PASS.
- [x] **Step 5: Commit** `feat(ops-control): visão de saúde e portal`.

### Task 2: `ops-control` — Load Generator

**Files:**
- Create: `.../load/{LoadConfig,LoadStatus,LoadPattern,LoadOperation,LatencyHistogram,GatewayClient,BaseRules,LoadRun,LoadService,LoadController}.java`
- Modify: `OpsEvents.publish(String type, Object payload)`, `application.yml` (`ops.gateway.url`)
- Test: `load/{LoadConfigTest,LatencyHistogramTest,LoadServiceTest,LoadControllerTest}`

**Interfaces:**
- `GatewayClient`: `String createAccount(String owner, BigDecimal balance)`, `Result send(LoadOperation, Request)`; `java.net.http.HttpClient` HTTP/1.1 (não prende carrier threads no Java 21), conexão 3 s, resposta 10 s.
- `LoadPattern.targetRps(LoadConfig, double elapsedSeconds)`.

- [x] **Step 1: Testes que falham**
  - `LoadConfigTest`: limites da tabela → `FaultInvalidParamException`; mix vazio → 400; mix com `interbank`, `statement` ou `notification` no lite → 409 `requer perfil completo`; os três perfis em instantes conhecidos.
  - `LatencyHistogramTest`: percentis de 1..100 ms; vazio → nulo; acima de 10 s cai na última faixa.
  - `LoadServiceTest` (gateway WireMock): `reachesTargetRpsAndCountsByStatus`; `slowGatewayNeverExceedsUsersAndDropsTheRest`; `concurrentStartsYieldOneRun`; `stopEndsQuicklyWithRequestsInFlight`; `baseRulesAreInstalledWithExpiryAndRemoved`; `businessErrorsProduce404And422`; `gatewayDownIs502AndLeavesNothingRunning`.
  - `LoadControllerTest`: 204 sem carga; 400 em `problem+json`.
- [x] **Step 2:** rodar → FAIL.  **Step 3:** implementar.  **Step 4:** → PASS.
- [x] **Step 5: Commit** `feat(ops-control): load generator`.

### Task 3: UI — Mission Control, Developer Portal e Trace Explorer

**Files:**
- Create: `ui/ops-center/src/pages/{MissionControl,DeveloperPortal,TraceExplorer}.tsx`, `src/components/{ComponentCard,AlertList}.tsx`, `src/grafana.ts`, `src/format.ts`
- Modify: `App.tsx` (tela inicial `#/mission`), `Layout.tsx`, `api.ts`, `types.ts`, `theme.css`
- Test: `grafana.test.ts`, `pages/{MissionControl,DeveloperPortal,TraceExplorer}.test.tsx`

- `grafana.ts`: `traceQuery({service?, onlyErrors, minDurationMs?, status?})`, `isTraceId(s)` (1 a 32 hex), `exploreUrl(base, query, from)`.

- [x] **Step 1: Testes que falham:** badges por estado com o motivo; bloqueado no lite; falha de rede mantém a última foto e avisa que está desatualizada; `exploreUrl` decodifica para o painel do Tempo; traceId inválido não abre nada.
- [x] **Step 2:** implementar; `npm test` e `npm run build` → PASS.
- [x] **Step 3: Commit** `feat(ui): Mission Control, Developer Portal e Trace Explorer`.

### Task 4: UI — Load Generator

**Files:**
- Create: `src/pages/LoadGenerator.tsx`, `src/components/{LoadForm,LineChart}.tsx`
- Modify: `events.ts` (`subscribe` aceita `onLoad`), `api.ts`, `types.ts`
- Test: `pages/LoadGenerator.test.tsx`

- [x] **Step 1: Testes que falham:** envia o corpo do contrato; botão "Inundar um endpoint" zera os outros pesos; a série do `GET` continua com o SSE sem duplicar segundos; no lite, os três pesos ficam bloqueados; aviso quando o erro de base é ≥ 1% (impede a recuperação verificada).
- [x] **Step 2:** implementar → PASS.
- [x] **Step 3: Commit** `feat(ui): Load Generator`.

### Task 5: E2E, medição e documentação

**Files:**
- Create: `scripts/ops-e2e.sh`
- Modify: `scripts/test-scripts.sh`, `Makefile` (`ops-e2e`), `README.md`, o design (10.2)

- [x] **Step 1:** `scripts/ops-e2e.sh full` com a stack no ar: portal e os Swaggers respondem; carga de 30 s atinge ≥ 90% do alvo; as métricas da fintech sobem no Prometheus; `redis-down` leva o Redis a DOWN e a correção o traz de volta; parar a carga remove as regras de base.
- [x] **Step 2:** o mesmo em `lite`.
- [x] **Step 3:** `scripts/measure-memory.sh` com carga ligada, dentro do limite.
- [x] **Step 4:** telas conferidas no navegador, inclusive o Trace Explorer abrindo um trace no Grafana.
- [x] **Step 5: Commit** `test: E2E da Fase 3 e documentação`.
