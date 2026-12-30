# BankFake Incident Response Academy — Design

Data: 2026-12-11
Status: rascunho para aprovação

Legenda: **[decidido]** = decidido com o dono do projeto · **[proposta]** = escolha do arquiteto, pode ser corrigida · **[construtor]** = deixado para quem implementa.

---

## 1. Intenção

Um dev que quer aprender observabilidade **de forma real** sobe, no próprio notebook, uma fintech de mentira totalmente instrumentada, recebe incidentes sem saber a causa, investiga com Grafana, Prometheus, Loki e Tempo **de verdade**, prova a causa raiz com evidências e vê o sistema se recuperar. A sensação deve ser a de um plantão de produção.

O código de negócio é cenário. O produto é a experiência de investigar, diagnosticar e recuperar.

### Objetivos
- Todo sintoma investigado é **real**: container parado de verdade, rede degradada de verdade, heap crescendo de verdade, pool de conexões esgotado de verdade.
- O aluno usa as ferramentas que vai encontrar no trabalho (PromQL, LogQL, TraceQL, Grafana Explore), não uma imitação.
- Missões gamificadas com pontuação que mede **como** o aluno investigou, não só se acertou.
- Pós-mortem de cada missão que mostra o "caminho do especialista".
- Roda com `docker compose up` em um notebook de 8 GB.

### Não-objetivos
- Multiusuário, login, ranking online.
- Deploy em nuvem ou Kubernetes.
- Anti-trapaça (o aluno pode rodar `docker ps`; não vamos impedir).
- Correção bancária de verdade (razão contábil de dupla entrada, conciliação etc.). O domínio é simples e plausível.

### Anti-objetivos (falha mesmo que "funcione")
- Sinais artificiais: uma falha que só existe como `if (chaos) throw` quando ela poderia acontecer de verdade.
- Exigir mais de 8 GB para o perfil completo.
- A central de operações substituir o Grafana a ponto de o aluno não aprender as ferramentas reais.
- Missão impossível de resolver (ex.: falha de Kafka no perfil sem Kafka).

## 2. Restrições

- **[decidido]** Java 21 + Spring Boot 3 nos seis serviços de negócio.
- **[decidido]** Docker Compose.
- **[decidido]** Perfil completo: mínimo 8 GB de RAM (≈6 GB alocados ao Docker), recomendado 16 GB. Perfil lite para máquinas mais fracas.
- **[decidido]** Plano de controle com falhas reais (abordagem A, abaixo). Requer montar `/var/run/docker.sock` no serviço de controle — aceitável em laboratório local, documentado no README.

## 3. Abordagens consideradas

| | Abordagem | Trade-off | Decisão |
|---|---|---|---|
| A | Plano de controle central com falhas reais em três camadas (Docker API, rede, dentro da JVM) + falhas por endpoint | Mais peças; precisa do socket do Docker; sinais 100% reais; estado central permite combinar e desfazer | **Escolhida [decidido]** |
| B | Tudo simulado dentro das aplicações (Chaos Monkey for Spring Boot + flags) | Simples e portável, mas "banco fora" vira exceção falsa; Hikari nunca esgota de verdade | Rejeitada: viola "de forma real" |
| C | Ferramentas externas soltas (Pumba, scripts) chamadas pela UI | Sem estado central: difícil combinar falhas, validar evidência e garantir que a correção desfaz tudo. Chaos Mesh exige Kubernetes | Rejeitada |

Também considerado e rejeitado: trocar Java por Node/NestJS/Python para economizar ~1,3 GB. Perde os cenários de JVM (heap, GC, pool de threads, HikariCP) e o mercado-alvo (fintechs) é majoritariamente JVM. **[decidido]** Java. GraalVM native também rejeitado: build pesado e esconde exatamente as métricas da JVM que o aluno deve estudar.

## 4. Visão geral da arquitetura

```
                       ┌──────────────────────── Ops Center (React + Vite) ───────────────────────┐
                       │ Home · Mission Control · Chaos Center · Sandbox · Training · History ·   │
                       │ Developer Portal · Trace Explorer · Load Generator                       │
                       └───────────────────────────────┬──────────────────────────────────────────┘
                                                       │ REST + SSE
                                                ┌──────▼──────┐   Docker API   ┌─────────────┐
                                                │ ops-control │───────────────▶│ containers  │
                                                │ (Spring)    │── Toxiproxy ──▶│ rede        │
                                                │             │── /chaos ─────▶│ JVMs        │
                                                │             │── proxy ──────▶│ Grafana     │
                                                └──────┬──────┘                └─────────────┘
 cliente / load gen                                    │
      │                                                │
 ┌────▼────────┐   ┌──────────────────┐   ┌───────────────┐   ┌────────────────────┐
 │ api-gateway │──▶│ transfer-service │──▶│ fraud-service │   │ external-bank-mock │
 └─────────────┘   │  (orquestra)     │──▶│               │   │ (WireMock)         │
                   │                  │──▶ account-service    └────────▲───────────┘
                   │                  │────────── via Toxiproxy ───────┘
                   └───────┬──────────┘
                           │ Kafka: transfer-events
                 ┌─────────┴──────────┐
        ┌────────▼────────┐  ┌────────▼─────────────┐
        │ statement-svc   │  │ notification-service │──▶ DLQ
        └─────────────────┘  └──────────────────────┘

Postgres · Redis — acessados pelos serviços através do Toxiproxy · Kafka (KRaft) — acesso direto (ver 6.1)
OTel Collector → Tempo (traces) · Loki (logs) ; Prometheus (scrape de métricas) ; Grafana
Exporters: postgres-exporter, redis-exporter, kafka-exporter
```

### 4.1 Serviços de negócio

| Serviço | Responsabilidade | Dependências |
|---|---|---|
| api-gateway | Spring Cloud Gateway. Gera `X-Request-Id`, extrai `userId`, coloca ambos em baggage. Roteamento para os serviços. | Redis (rate limit opcional) |
| account-service | Contas, saldo, débito/crédito. Cache de saldo no Redis. | Postgres, Redis |
| transfer-service | Orquestra a transferência: valida conta (account), consulta antifraude (fraud), para transferências interbancárias chama o banco externo, efetiva débito/crédito, publica `TransferCompleted`/`TransferFailed` no Kafka. Resilience4j (retry, circuit breaker, timeout) nas chamadas a fraud e banco externo. | account, fraud, external-bank-mock, Postgres, Kafka |
| fraud-service | Score de risco por regras simples (valor, velocidade de transações). Contadores de velocidade no Redis. | Redis, Postgres |
| statement-service | Consome eventos e monta extrato. | Kafka, Postgres |
| notification-service | Consome eventos e "envia" notificação (persiste + loga). Retry com backoff e DLQ (`transfer-events.DLQ`). | Kafka, Postgres |
| external-bank-mock | WireMock standalone simulando um banco/SPI externo. | — |

**[proposta]** Fluxo da transferência é orquestrado pelo transfer-service (gateway → transfer → {account, fraud, banco externo} → Kafka → {notification, statement}). A spec original desenhava uma cadeia linear Gateway→Account→Fraud→Transfer→Notification; a versão orquestrada é como fintechs de verdade costumam funcionar e o trace continua mostrando a jornada inteira, incluindo o salto assíncrono via Kafka (link de contexto no header da mensagem).

**[proposta]** Um único Postgres com um schema por serviço (economia de memória). O `ops-control` **não** usa esse Postgres: ele guarda missões, histórico e consultas em SQLite num volume próprio, para que "Database Down" e falhas de rede no Postgres não derrubem o estado da missão.

**[proposta]** Tomcat **sem** virtual threads nos serviços e com `server.tomcat.threads.max` baixo (ex.: 40), para que o esgotamento do pool de threads seja real e alcançável. HikariCP com `maximum-pool-size` pequeno (ex.: 10) pelo mesmo motivo.

**[proposta]** Saldo de contas usa lock pessimista por linha (`SELECT ... FOR UPDATE`), o que torna o cenário de deadlock real (ver catálogo).

### 4.2 Infraestrutura e orçamento de memória

Todo container tem `mem_limit` no Compose. Números são metas, a serem validadas medindo.

| Componente | Meta |
|---|---|
| 6 serviços Spring (`-Xmx176m`, SerialGC, MaxMetaspaceSize, Xss reduzido, AppCDS) + agente OTel | ~300–380 MB cada |
| ops-control | ~350 MB |
| external-bank-mock (WireMock, `-Xmx96m`) | ~150 MB |
| Kafka KRaft nó único (heap 512 MB) | ~700 MB |
| Postgres + Redis + Toxiproxy | ~250 MB |
| OTel Collector, Prometheus (retenção 24h, scrape 15s), Loki e Tempo em binário único com retenção curta, Grafana | ~800 MB |
| Exporters (postgres, redis, kafka) | ~60 MB |
| UI (estática servida por nginx) | ~20 MB |
| **Total perfil completo** | **~4,5–5,6 GB** |

**[proposta]** Sem cAdvisor (pesado). CPU/memória por container vêm da Docker Stats API consultada pelo ops-control; CPU/memória/threads das JVMs vêm do Micrometer.

### 4.3 Perfis

- **completo [decidido]:** tudo acima.
- **lite [decidido]:** api-gateway, account-service, transfer-service, Postgres, Redis, Toxiproxy, stack de observabilidade, ops-control, UI. Sem Kafka, fraud, statement, notification, external-bank-mock. **[proposta]** transfer-service lê `bankfake.profile=lite` e pula a chamada de antifraude, transferências interbancárias e a publicação de eventos.
- **[decidido]** No lite, missões e botões que dependem de componentes ausentes aparecem bloqueados com "requer perfil completo". Cada cenário declara o perfil mínimo.
- **[proposta]** Meta do lite: ≤ 3,5 GB medidos, para máquinas de 6 GB. Abaixo de 6 GB não é suportado.
- Implementação com `profiles:` do Docker Compose. **[construtor]** comandos exatos.

### 4.4 Plataformas e imagens [proposta]
- Suportadas: Linux, macOS (Apple Silicon e Intel) com Docker Desktop ou equivalente, Windows com Docker Desktop + WSL2. Todas as imagens de terceiros escolhidas precisam ter build arm64 e amd64.
- As imagens dos serviços Java são construídas localmente por `docker compose build` (Dockerfile multi-stage com Maven e camadas do Spring Boot). Publicar imagens prontas num registry fica para depois.
- Se o `tc netem` via Pumba não funcionar na plataforma, o ops-control detecta isso na inicialização e marca Packet Loss e Network Delay como indisponíveis, como faz com as falhas do perfil lite.

## 5. Observabilidade

### 5.1 Métricas
- Micrometer + `/actuator/prometheus` em todos os serviços; Prometheus faz scrape.
- Cobertura exigida pela spec: request count, success/error rate, duração e p50/p95/p99 (histogramas `http_server_requests` com `uri`, `method`, `status`, `outcome`), CPU, memória, threads (JVM), Kafka lag (kafka-exporter), throughput e retries (métricas do cliente Kafka + contadores próprios), DLQ count (contador próprio + offset do tópico DLQ), Hikari pool e conexões, slow queries (postgres-exporter com `pg_stat_statements`), Redis (redis-exporter), Resilience4j (estado do circuit breaker, retries).
- Tempo metrics-generator ligado para gerar **service graph** e métricas de span no Prometheus.

### 5.2 Logs
- JSON com os campos: `timestamp`, `level`, `service`, `traceId`, `spanId`, `requestId`, `userId`, `message`, `exception`.
- `requestId` e `userId` nascem no gateway e viajam como **baggage** W3C; cada serviço os coloca no MDC.
- **[proposta]** Envio: agente OpenTelemetry Java exporta logs via OTLP → Collector → Loki (endpoint OTLP do Loki). **[construtor]** se o encoder JSON é o structured logging nativo do Spring Boot ou logstash-encoder, desde que os campos acima existam em stdout e no Loki.

### 5.3 Traces
- **[proposta]** Agente OpenTelemetry Java (auto-instrumentação de HTTP, JDBC, Redis, Kafka) → Collector → Tempo. Propaga traceparent e baggage, inclusive pelos headers do Kafka.
- Trace completo de uma transferência mostra gateway, transfer, account, fraud, banco externo, publicação no Kafka e os consumidores (notification, statement).

### 5.4 Alertas
- **[decidido] Duas famílias de alertas:**
  - **De sintoma (estilo SLO):** o que o cliente sente, por jornada (transferência, saldo, extrato, notificação). Por exemplo: taxa de erro das transferências > 5%, p99 da consulta de saldo acima do alvo, notificações atrasadas.
  - **De causa:** as regras técnicas listadas abaixo.
  - Cada regra tem um rótulo `familia=sintoma|causa`, que o ops-control usa para filtrar o que mostra durante missões (ver 7.2a).
- **[proposta]** Regras de alerta no Prometheus (sem Alertmanager, para economizar memória). O ops-control lê `/api/v1/alerts` e mostra em Mission Control e numa central de alertas. Regras mínimas: taxa de erro 5xx por serviço, p99 por endpoint, serviço fora (`up == 0`), Hikari pendente, consumer lag, DLQ crescendo, circuit breaker aberto, heap > 85%, CPU alta, threads Tomcat ocupadas > 90%.

### 5.5 Dashboards (provisionados como código)
- **Executivo:** disponibilidade, TPS, taxa de sucesso, taxa de erro, latência média.
- **Aplicação:** requests, p95, p99, erros HTTP; **visão RED por endpoint** (taxa, erros, duração por `uri`) **[decidido]**.
- **Kafka:** consumer lag, throughput, retries, DLQ.
- **Banco:** conexões, uso do pool, slow queries.
- **Logs:** logs em tempo real, top exceptions, erros por serviço.
- **Tracing:** busca de traces, service graph, jornada completa da requisição.
- **JVM [proposta]:** heap, GC, threads, CPU por serviço (necessário para os cenários Senior).

### 5.6 OpenAPI
- springdoc-openapi em todos os serviços (Swagger UI + OpenAPI 3). Gateway com springdoc WebFlux.
- Developer Portal na UI com links para os seis Swaggers.

## 6. ops-control (plano de controle)

Serviço Spring Boot que concentra: injeção e correção de falhas, Load Generator, motor de missões, validação de evidências, pontuação, histórico, proxy do Grafana e APIs para a UI. **[proposta]** O nome `ops-control` substitui o `chaos-control` mencionado na conversa, porque o serviço faz mais do que caos. Ele **não** é instrumentado como parte da fintech nos dashboards de negócio (evita poluir o que o aluno investiga). **[proposta]**

### 6.1 Camadas de injeção [decidido]

1. **Containers** (Docker Engine API via socket): `stop`, `pause`, `restart`, `kill`.
2. **Rede:**
   - Toxiproxy entre os serviços e Postgres, Redis e external-bank-mock: `latency`, `timeout`, `reset_peer`, `bandwidth`, `down`.
   - **[decidido na Fase 1]** O Kafka **não** passa pelo Toxiproxy: os endereços anunciados (`advertised.listeners`) tornam o proxy frágil. "Kafka Down" é `docker stop`; atraso e perda de pacotes no Kafka usam o Pumba (abaixo).
   - Perda de pacotes e atraso no nível da interface: **[proposta]** `tc netem` aplicado por um container Pumba de vida curta lançado pelo ops-control via Docker API no namespace de rede do alvo. Funciona no Docker Desktop (Mac/Windows) porque roda dentro da VM do Docker.
3. **Dentro da JVM:** módulo `chaos-agent` (biblioteca Spring compartilhada) que expõe `/chaos/*` em cada serviço, protegido por um token compartilhado com o ops-control e acessível só pela rede interna do Compose.

### 6.2 Falhas por endpoint [decidido]

Regra = `{serviço, método, rota | chamada de saída, tipo, proporção 0–100%, parâmetros, duração}`.
- Tipos: status HTTP (500, 503, 429, 400…), latência fixa ou com jitter, timeout, exceção lançada, resposta lenta.
- Pode mirar a **entrada** (ex.: `POST /transfers`) ou uma **chamada de saída** (ex.: transfer → fraud), aplicada no cliente HTTP. Falhas de saída disparam o Resilience4j de verdade (retries, circuit breaker abrindo).
- Implementação: filtro de servlet para entrada, interceptor do cliente HTTP para saída, ambos no `chaos-agent`.

### 6.3 Catálogo de falhas

Cada botão do Sandbox gera um incidente que aparece em métricas, logs, traces e alertas, porque a falha é real.

| Falha | Mecanismo |
|---|---|
| Success | Remove todas as falhas e mantém tráfego normal |
| HTTP 500 | Regra de endpoint (500 em X% de um endpoint) |
| Database Down | Docker `stop` no Postgres |
| Redis Down | Docker `stop` no Redis |
| Kafka Down | Docker `stop` no Kafka |
| High Latency | Regra de endpoint (latência) em um serviço |
| External Bank Timeout | Toxiproxy `timeout` no proxy do external-bank-mock |
| Fraud Service Down | Docker `stop` no fraud-service |
| Notification Failure | `chaos-agent` no consumidor de notification: processamento falha → retries → DLQ |
| Memory Leak | `chaos-agent` retém objetos no heap até GC intenso e OOMKilled pelo limite do container |
| CPU Spike | `chaos-agent` ocupa núcleos com laço de CPU |
| Thread Pool Exhaustion | `chaos-agent` prende threads do Tomcat em requisições lentas (com o pool pequeno, esgota de verdade) |
| Retry Storm | Falha no downstream + `chaos-agent` troca a política de retry do Resilience4j para agressiva, sem backoff |
| Dead Letter Queue Growth | Mensagens "venenosas" publicadas no tópico; o consumidor não consegue processar e manda para a DLQ |
| Consumer Lag | `chaos-agent` adiciona atraso no processamento do consumidor (ou pausa o consumidor) enquanto o produtor segue |
| Packet Loss | `tc netem loss` via Pumba no container alvo |
| Network Delay | `tc netem delay` via Pumba no container alvo |
| Connection Pool Exhausted | `chaos-agent` abre transações que seguram conexões (`pg_sleep`) até o Hikari esgotar |
| Circuit Breaker Open | Falha de saída transfer → fraud acima do limiar até o circuito abrir |
| Deadlock | `chaos-agent` dispara transferências concorrentes A→B e B→A; Postgres detecta deadlock real (SQLSTATE 40P01) |
| Slow Query | Toxiproxy `latency` no Postgres (decidido na Fase 2, ver 10.1) |
| Redis Timeout | Toxiproxy `latency`/`timeout` no Redis |

### 6.4 Chaos Center
- Ativa várias falhas ao mesmo tempo, mostra as ativas e permite desligar uma a uma ou todas.
- Durante uma missão, Sandbox e Chaos Center ficam **bloqueados** e não revelam as falhas ativas.

### 6.5 Correção automática
- Cada falha sabe se desfazer (start do container, remoção do toxic, desligar regra, liberar heap/threads, restaurar retry, drenar/reprocessar DLQ quando aplicável).
- Depois da correção, o ops-control espera a **recuperação verificada**: health checks verdes, taxa de erro e latência de volta abaixo do limiar, alertas resolvidos. A UI mostra "✅ Root cause confirmada → Aplicando correção… → Sistema recuperado", com o antes e depois das métricas principais.

### 6.6 Load Generator [decidido]
- Embutido no ops-control, com virtual threads (aqui sim) para gerar carga.
- Configura: RPS, usuários simulados, latência e taxa de erro de base, duração.
- Perfis: constante, rampa, pico (burst), mix por endpoint (ex.: 70% saldo / 30% transferência).
- Pode inundar um único endpoint.
- **[proposta]** Gera também erros de negócio legítimos (422 saldo insuficiente, 404 conta inexistente) para ensinar a separar 4xx de 5xx.
- Resultados em tempo real na UI via SSE (RPS atingido, p50/p95/p99, erros por status).
- Missões ligam um tráfego de base automaticamente.

## 7. Training Center

### 7.1 Cenários como dados
Cada cenário é um arquivo YAML no repositório:
- `id`, `nivel` (Junior, Pleno, Senior, Staff), `perfilMinimo` (lite/completo)
- `sintomas`: lista de frases; uma é sorteada (ex.: "Clientes relatam que transferências estão demorando.")
- `carga`: perfil de tráfego de base
- `falhas`: lista de falhas do catálogo com parâmetros
- `respostaCorreta`: lista de pares `{componente, tipoDeFalha}` (Staff tem vários)
- `evidencias`: regras para validar evidências (ver 7.3)
- `caminhoDoEspecialista`: markdown com a solução comentada e as 2–3 consultas que levam à causa mais rápido
- `dica`: texto usado após 3 erros

Níveis (conteúdo inicial):
- **Junior:** HTTP 500, timeout, banco fora.
- **Pleno:** Kafka lag, Redis fora, pool de conexão esgotado, circuit breaker aberto.
- **Senior:** esgotamento de threads, retry storm, vazamento de memória, deadlock.
- **Staff:** falhas combinadas (ex.: Kafka fora + Redis fora + timeout do banco externo).

**[proposta]** Pelo menos 3 cenários por nível no primeiro lançamento (12 no total), cada um com solução comentada.

### 7.2 Fluxo da missão
1. Aluno escolhe um nível. O sistema sorteia um cenário compatível com o perfil em execução.
2. Liga a carga de base e espera o aquecimento (métricas estáveis).
3. Injeta as falhas e registra o instante (oculto até o fim).
4. Mostra só o sintoma. Começa o cronômetro.
5. O aluno investiga livremente: Grafana (via proxy), Mission Control, alertas, health checks, Swagger. Sem dicas diretas.
6. O aluno responde (7.3). Erro custa pontos e a missão continua. Depois de 3 erros, a dica fica disponível, com custo.
7. Acertou: correção automática + recuperação verificada (6.5).
8. Mostra o placar e o pós-mortem; grava no histórico.
9. **[proposta]** O aluno pode desistir: a correção roda, a solução comentada aparece e o placar é zero.

### 7.2a O que a central mostra durante a missão [decidido: gradual por nível]
- **Junior:** tudo visível. O Mission Control mostra os badges de cada componente (✅/⚠️/❌) e os alertas de causa e de sintoma. O aprendizado está em confirmar o diagnóstico com evidência.
- **Pleno, Senior e Staff:** modo só-sintomas. O Mission Control troca os badges de componente por um painel de jornadas (disponibilidade, latência e taxa de erro de transferência, saldo, extrato e notificação) e mostra só alertas de sintoma. Os sinais de causa continuam existindo no Prometheus e no Grafana: o aluno precisa ir até lá.
- Fora de missões (Sandbox, Chaos Center), tudo fica sempre visível.
- O uso do Mission Control não entra na pontuação. Só as consultas no Grafana contam.

### 7.3 Resposta [decidido: componente + tipo de falha + evidência]
- **Componente:** serviço ou peça de infraestrutura afetada.
- **Tipo de falha:** lista de ~20 opções, com distratores plausíveis.
- Staff: um par por falha injetada. **[proposta]** O aluno envia todos os pares de uma vez. A missão só termina quando todos estão certos. Cada envio com algum par errado custa −50 (por envio, não por par), e a resposta mostra quantos pares estão certos, sem dizer quais.
- **Evidência (opcional, vale pontos):**
  - **traceId:** o ops-control busca no Tempo; válido se o trace está na janela do incidente e tem um span do componente certo com erro ou acima do limiar de latência.
  - **PromQL:** roda no Prometheus na janela do incidente; válida se referencia uma das métricas associadas ao cenário, filtra o serviço certo (quando aplicável) e o resultado mostra a anomalia em relação à linha de base.
  - **LogQL ou linha de log:** roda no Loki (ou busca a linha exata); válida se os resultados vêm do serviço certo e batem com o padrão do sintoma definido no cenário.
- Validação do par componente/falha é exata; não há texto livre a interpretar.

### 7.4 Rastreamento da investigação [decidido]
- O Grafana é acessado **através do ops-control** (proxy reverso em `/grafana`, Grafana com `serve_from_sub_path` e acesso anônimo de editor).
- O proxy registra cada `POST /api/ds/query` e chamadas de busca do Tempo: horário, tipo de datasource (Prometheus, Loki, Tempo) e expressão.
- Como é um único usuário local, toda consulta feita durante a janela da missão pertence à missão.
- **[proposta] O que conta como consulta:** o proxy separa as consultas que o aluno escreve no Explore das consultas disparadas por painéis de dashboard (o Grafana envia identificadores de dashboard/painel nessas requisições) e do auto-refresh.
  - **Consulta** (para eficiência e para a linha do tempo do pós-mortem) = execução no Explore com expressão nova, ou trace aberto por ID.
  - **Abrir um dashboard** conta como um evento "viu o dashboard X" na linha do tempo. Não conta no teto de consultas.
  - **Amplitude:** um pilar conta como usado se o aluno fez uma consulta no Explore naquele datasource **ou** abriu um dashboard daquele pilar (Logs → Loki, Tracing → Tempo, os demais → Prometheus).
- Acesso direto ao Grafana pela porta própria **[proposta]** não é exposto no perfil padrão, para manter a medição honesta (pode ser habilitado no Compose).

### 7.5 Pontuação [proposta]
Total máximo 1000:
- Causa raiz correta: 400 (obrigatório para pontuar o resto)
- Tempo para diagnóstico: até 250, decaindo linearmente do tempo-alvo do nível até 3× o tempo-alvo
- Evidências válidas: até 200 (trace 80, métrica 60, log 60)
- Amplitude da investigação (usou métricas, logs e traces): até 100 (≈33 por pilar consultado)
- Eficiência: −5 por consulta acima de um teto por nível (mínimo 0 neste componente)
- Penalidades: −50 por resposta errada, −100 pela dica

Ranks: < 400 Trainee · 400–599 Junior Investigator · 600–799 Pleno Investigator · 800–899 Senior Investigator · ≥ 900 Staff Investigator.

## 8. Incident History e Replay [decidido: os dois]

Cada tentativa guarda: cenário, sintoma sorteado, seed/parâmetros, início e fim, tempo de resolução, respostas (certas e erradas), evidências e se foram válidas, consultas registradas, dica usada, placar e rank.

- **Jogar de novo:** reinjeta exatamente o mesmo cenário e parâmetros para tentar bater o próprio placar.
- **Pós-mortem:** linha do tempo com a injeção da falha, o primeiro alerta, cada consulta do aluno em ordem, as respostas e a recuperação. Destaca onde o aluno ficou parado e mostra, ao lado, o caminho do especialista com as consultas certas como links clicáveis para o Grafana Explore.
- Telemetria bruta não é guardada (a retenção é curta). O pós-mortem usa o que o ops-control registrou. **[proposta]**

## 9. Ops Center (UI)

**[proposta]** Idioma: interface, sintomas, dicas e soluções comentadas em português (pt-BR), sem i18n. Nomes de telas e ranks ficam em inglês, como na spec (Mission Control, Senior Investigator).

**[proposta]** React + Vite + TypeScript, servido por nginx. Visual de central de operações (tema escuro). Atualização em tempo real por SSE.

- **Home:** status geral, atalhos para começar uma missão ou abrir o Sandbox.
- **Mission Control:** saúde de Gateway, Account, Transfer, Fraud, Statement, Notification, Kafka, PostgreSQL, Redis (✅/⚠️/❌), CPU, memória, latência, alertas ativos, incidentes ativos. Durante missões Pleno+, troca para o modo só-sintomas (7.2a).
- **Chaos Center:** combinação de várias falhas (6.4).
- **Sandbox:** um botão por falha do catálogo, mais configuração de falhas por endpoint.
- **Training Center:** escolha de nível, sintoma, cronômetro, formulário de resposta, dica, placar, pós-mortem.
- **Incident History:** lista de tentativas, filtros, replay, pós-mortem.
- **Developer Portal:** links para os seis Swaggers.
- **Trace Explorer:** **[proposta]** atalho para o Grafana Explore com Tempo (busca por traceId, serviço, status), via proxy. Não reimplementa visualização de trace.
- **Load Generator:** formulário (6.6) e gráficos ao vivo.

## 10. Ordem de entrega [proposta]

Cada fase termina com algo que funciona sozinho.

1. **Fintech observável:** seis serviços, infraestrutura, Compose com perfis e limites de memória, métricas/logs/traces, dashboards, alertas, Swagger. Pronto quando uma transferência aparece com trace completo no Tempo, logs correlacionados no Loki e métricas nos dashboards, dentro do orçamento de memória medido.
2. **Plano de controle:** ops-control, `chaos-agent`, Toxiproxy, Pumba, falhas por endpoint, todo o catálogo, correção com recuperação verificada, Sandbox e Chaos Center na UI. **[entregue]** (status e decisões na seção 10.1)
3. **Operação:** Mission Control, Load Generator, Developer Portal, Trace Explorer. **[entregue]** (status e decisões na seção 10.2)
4. **Academia:** cenários YAML, missões, validação de evidências, proxy do Grafana com rastreamento, pontuação, histórico, replay e pós-mortem, 12 cenários com solução comentada.

### 10.1 Status da Fase 2 (plano de controle)

**Entregue nesta fase:**
- [x] 6.1 Camadas de injeção: containers (Docker), rede (Toxiproxy em Postgres, Redis e external-bank; Pumba com `tc netem`) e JVM (`chaos-agent` nos serviços servlet).
- [x] 6.2 Falhas por endpoint (entrada e saída, com Resilience4j real).
- [x] 6.3 Catálogo de 22 falhas, cada uma com teste "injeta → sinal aparece → corrige → recupera".
- [x] 6.4 Chaos Center (ativar várias, listar, desligar uma a uma ou todas).
- [x] 6.5 Correção automática com recuperação verificada (3 leituras seguidas a cada 5 s, até 180 s).
- [x] 9 Sandbox e Chaos Center na UI (ops-center, `localhost:8000`).

Fica para as fases seguintes: Mission Control, Load Generator (6.6) e Trace Explorer (Fase 3).

**Decisões novas da Fase 2:**
- **Gateway sem chaos-agent.** O api-gateway não expõe `/chaos` e não o roteia (`/api/chaos/...` responde 404). As falhas de entrada miram o serviço de trás diretamente. A seção 6.1 previa o `chaos-agent` em cada serviço.
- **Slow query por toxic.** A falha `slow-query` adiciona `latency` de 800 ms no proxy do Postgres, sem remover índice. É reversível e não exige DDL. Resolve a escolha "construtor escolhe" da seção 6.3.
- **faultIds são os ids do catálogo** (`database-down`, `circuit-breaker-open` etc.). A regra de endpoint personalizada usa `custom-endpoint` e fica fora das 22 falhas.
- **Janela de 90 s no alerta `DLQCrescendo`** (`increase(bankfake_dlq_total[90s]) > 0`). O alerta zera a tempo de a verificação de recuperação de 180 s passar. Com janela de 5 min, a recuperação seria impossível enquanto a DLQ tivesse mensagens recentes.
- **Reconciliação no boot é assíncrona.** Falhas órfãs (`ACTIVE` ou `CORRECTING` no SQLite) são revertidas em segundo plano depois do boot, porque a reversão pode esperar o agente voltar (até ~60 s). Por isso a API pode mostrar uma falha ainda `CORRECTING` logo após o restart.
- **Imagens do Pumba** `gaiaadm/pumba:1.6.0` e `nicolaka/netshoot:v0.13`, ambas no Docker Hub (multi-arch), configuráveis. O plano previa `ghcr.io/alexei-led/*`, que não pôde ser verificado (blobs do ghcr bloqueados no ambiente de nuvem).

### 10.2 Status da Fase 3 (operação)

**Entregue nesta fase:**
- [x] 9 Mission Control: saúde dos componentes, métricas por serviço e alertas, na tela inicial.
- [x] 6.6 Load Generator, com resultados ao vivo.
- [x] 9 Developer Portal, com os links de Swagger e OpenAPI de cada serviço.
- [x] 9 Trace Explorer, que abre a busca ou um trace pelo ID no Grafana.

Fica para a Fase 4: a tela Home, o modo "só sintomas" do Mission Control e o proxy do Grafana com rastreamento. Até lá, o Trace Explorer aponta direto para o Grafana (`ops.portal.grafana-url`).

**Decisões novas da Fase 3:**
- **Carga máxima de 200 req/s (pico de 300).** Medido sem erro 5xx no perfil full.
- **Heap de 176 MB nos serviços Java.** Sob carga, a memória fora da heap chega a cerca de 260 MiB; com `-Xmx256m` o container morria sem falha injetada. Account e transfer passaram a 512 MiB.
- **`memory-leak` vaza também memória direta** depois de encher a heap, para o container continuar terminando em `OOMKilled`.
- **Tempo sem compactação de blocos e com no máximo 1200 traces abertos.** Juntar blocos custa cerca de 200 MB, mais do que cabe no container. A retenção de 24 h continua. Todos os traces ficam guardados até 60 req/s; acima disso o Tempo recusa parte dos novos, inteiros, em vez de morrer por falta de memória.
- **WireMock sem diário de requisições**, que crescia sem limite durante a carga.

**Ajustes depois do QA no Windows (2026-12-30):**
- **Teto de memória do full em 5714 MiB e do lite em 3584 MiB** (eram 5298 e 3168). Coletor com 256 MB e Tempo com 512 MB: com 96 e 256, os dois caíam ou travavam no Docker Desktop. Nenhum serviço foi cortado.
- **Amostragem no coletor** (`tail_sampling`): todos os traces até ~1500 spans/s; acima disso, erros, traces de mais de 1 s e 20% do resto. Substitui a promessa de guardar tudo até 60 req/s.
- **Coletor na distribuição `k8s`**, que tem os componentes usados aqui e metade do tamanho da `contrib`. O executável ocupa o limite do container como cache.
- **Falhas de rede conferidas e com prazo.** O Pumba é parado com SIGTERM (o `rm -f` o matava com a regra ativa), o ops-control confere a regra antes de declarar a correção, e a falha expira em 10 min.

## 11. Deixado para o construtor
- Portas, nomes de tópicos (além de `transfer-events` e sua DLQ), estrutura de pacotes, versões exatas de bibliotecas e imagens.
- Modelo de dados do domínio bancário, desde que suporte os cenários (incluindo o deadlock).
- Formato exato dos endpoints `/chaos` e da API do ops-control.
- Thresholds exatos de alertas, de validação de evidência e tempos-alvo por nível (ajustar medindo).
- Estratégia de testes, respeitando: cada falha do catálogo tem um teste de "injeta → sinal aparece → corrige → recupera".
