# BankFake Incident Response Academy

Fintech fictícia usada para ensinar observabilidade e resposta a incidentes. Os
serviços rodam em Docker Compose e são construídos com Java 21 e Spring Boot 3.

## Requisitos de hardware

- **Perfil completo (`full`):** mínimo de **8 GB de RAM**, sendo cerca de **6 GB
  alocados para o Docker**. Recomendado: **16 GB de RAM**.
- **Perfil lite (`lite`):** para máquinas mais fracas. Sobe apenas o essencial:
  gateway, account, transfer, postgres, redis, toxiproxy e a stack de observabilidade.

## Estrutura

- `pom.xml`: POM pai Maven (Java 21, BOMs do Spring Boot e Spring Cloud; Testcontainers vem do BOM do Spring Boot).
- `libs/bankfake-common`: biblioteca compartilhada entre os serviços.
- `services/`: serviços da fintech (adicionados nas próximas tarefas).
- `docs/`: documentação do curso.

### Organização de pacotes dos serviços

Cada serviço (`com.bankfake.<serviço>`) mantém a classe `*Application` na raiz e separa o restante em subpacotes:
`controller/` (endpoints REST), `service/` (regras de negócio), `repository/` (acesso a dados),
`model/` (entidades e enums), `dto/` (requests/responses), `client/` (chamadas a outros serviços),
`config/` (configuração), `consumer/` (listeners Kafka), `event/` (eventos e publicação) e `filter/` (api-gateway).

## Subindo a plataforma

Requisitos: Docker Engine com **Docker Compose >= 2.20** (necessário para
`depends_on` com `required: false`, usado para dependências que só existem no perfil `full`),
e a RAM indicada acima. `make` é opcional (veja os equivalentes abaixo).

### Windows

Os scripts em `scripts/` são bash, mas você não precisa de Git Bash, `jq`, `curl` nem `make`:
rode-os pelo container **runner** (veja "Rodar os testes em qualquer sistema" abaixo).
No PowerShell, suba e derrube a stack direto com o Docker Compose:

```powershell
docker compose --profile full up -d --build                          # completo
docker compose --env-file .env.lite --profile lite up -d --build     # lite
docker compose --profile '*' down                                    # derruba tudo
```

O perfil lite precisa de `BANKFAKE_PROFILE=lite` (o transfer-service o usa para ignorar
fraude/Kafka/banco externo). O `.env.lite` já define isso e `COMPOSE_PROJECT_NAME=bankfake`
(os containers se chamam `bankfake-*`). Alternativa sem `--env-file`:
`$env:BANKFAKE_PROFILE="lite"` (PowerShell) ou `export BANKFAKE_PROFILE=lite` (bash).

### Rodar os testes em qualquer sistema (container runner)

O serviço `runner` do Compose (perfil `tools`, imagem `docker/runner/Dockerfile`: Alpine com bash,
curl, jq, gawk e Docker CLI) roda os scripts dentro do Docker. O mesmo comando funciona no
PowerShell, no cmd, no Linux e no macOS; só é preciso o Docker. Com a stack no ar:

```
docker compose --profile tools run --rm runner scripts/smoke-e2e.sh full
docker compose --profile tools run --rm runner scripts/chaos-e2e.sh full
docker compose --profile tools run --rm runner scripts/ops-e2e.sh full
docker compose --profile tools run --rm runner scripts/measure-memory.sh full
docker compose --profile tools run --rm -e ONLY=redis-down,cpu-spike runner scripts/chaos-e2e.sh full
```

Troque `full` por `lite` no perfil lite. O runner monta a pasta do projeto em `/work` e o socket
do Docker (para `docker compose exec` no Kafka e `docker stats`), e acessa os serviços pelos nomes
da rede do Compose (`api-gateway`, `ops-control`, `prometheus`, `loki`, `tempo`). Ele só existe
durante o teste, então fica fora do orçamento de memória e da soma do `measure-memory.sh`. As falhas
de rede (`packet-loss`, `network-delay`) são aplicadas pelo ops-control com o Pumba, não pelo
runner: funcionam onde o kernel do Docker tem o módulo `sch_netem` (Docker Desktop/WSL2 tem).

```bash
make up        # perfil completo (todos os serviços)
make up-lite   # perfil lite (gateway, account, transfer + dados)
# sem make: docker compose --env-file .env.lite --profile lite up -d --build
make down      # derruba tudo, inclusive serviços de perfil
```

- API Gateway: <http://localhost:8080> (Swagger UI: <http://localhost:8080/swagger-ui.html>)
- Swagger UI por serviço: account `http://localhost:8081/swagger-ui.html`,
  transfer `:8082`, fraud `:8083`, statement `:8084`, notification `:8085`
  (os três últimos apenas no perfil `full`).
- Todas as portas são publicadas somente em `127.0.0.1`.

## Comandos

| Comando         | O que faz                                                   |
|-----------------|-------------------------------------------------------------|
| `make up`       | Sobe o perfil completo (`docker compose --profile full up -d --build`) |
| `make up-lite`  | Sobe o perfil lite (`BANKFAKE_PROFILE=lite docker compose --profile lite up -d --build`) |
| `make down`     | Derruba os containers                                       |
| `make test`     | Executa os testes Maven (`mvn -B test`)                     |
| `make smoke`    | Executa o teste de fumaça ponta a ponta (`scripts/smoke-e2e.sh full`)  |
| `make ops-e2e`  | Testa o Mission Control, o Load Generator e o portal, perfil full (`scripts/ops-e2e.sh full`) |
| `make chaos-e2e` | Injeta e corrige cada falha do catálogo, perfil full (`scripts/chaos-e2e.sh full`) |

## Configuração

O arquivo `.env` contém apenas valores padrão não secretos. Ajustes locais
ficam em `.env.local`, que não é versionado.

## Token do caos

O endpoint `/chaos` de cada serviço servlet (account, transfer, fraud, statement e
notification) exige o header `X-Chaos-Token` com o valor de `CHAOS_TOKEN`; sem o token
ou com um token errado a resposta é 401. O valor padrão está em `.env` e `.env.lite`
(`troque-este-valor`). Para trocar, edite `CHAOS_TOKEN` nesses arquivos, ou exporte a
variável no shell antes de subir a stack, e recrie os containers (`make down && make up`).

O api-gateway não tem o chaos-agent e não roteia `/chaos`: `/api/chaos/...` responde 404.
As falhas de entrada miram os serviços de trás, diretamente, e não pelo gateway.

## Aviso: socket do Docker (ops-control)

**O ops-control controla containers da sua máquina; use só em laboratório local.** Ele monta
`/var/run/docker.sock` e roda como root (`user: "0:0"` no Compose, porque o socket é `root:docker`
no host) para parar/subir containers e lançar o Pumba. Quem alcança a porta 8090 (publicada só em
127.0.0.1) ou o container tem, na prática, controle do Docker do host. Não exponha a porta nem use
em máquinas compartilhadas ou de produção.

## Plano de controle (Fase 2)

O ops-control injeta e corrige falhas na stack. Você opera pela UI **ops-center**, em
<http://localhost:8000> (porta publicada só em `127.0.0.1`). Duas telas são desta fase:

- **Sandbox** (`#/sandbox`): um botão por falha do catálogo, mais a regra de endpoint personalizada.
- **Chaos Center** (`#/chaos`): ativa várias falhas ao mesmo tempo, mostra as ativas e desliga uma a uma ou todas.

O nginx da UI encaminha `/api` ao ops-control (`127.0.0.1:8090` no host). A UI não fala direto com
os `/chaos` dos serviços: quem fala com eles é o ops-control, com o token descrito em
[Token do caos](#token-do-caos).

**Token:** antes de subir a stack, troque o valor padrão `troque-este-valor` de `CHAOS_TOKEN`
(veja [Token do caos](#token-do-caos)). O ops-control usa o mesmo valor.

**Socket do Docker:** o ops-control controla containers do host. Leia o
[aviso sobre o socket](#aviso-socket-do-docker-ops-control) antes de usar.

### Catálogo de falhas

São 22 falhas. A coluna *Perfil mínimo* é o menor perfil que a suporta. Uma falha `full` no perfil
lite aparece bloqueada na UI, e a API responde 409 `requer perfil completo`. As falhas de rede com
Pumba (`packet-loss` e `network-delay`) ficam indisponíveis quando o Pumba não consegue rodar.

| Id | Nome | Camada | Perfil mínimo |
|----|------|--------|---------------|
| `success` | Sucesso | `CONTAINER` | `lite` |
| `database-down` | Banco de dados fora do ar | `CONTAINER` | `lite` |
| `redis-down` | Redis fora do ar | `CONTAINER` | `lite` |
| `kafka-down` | Kafka fora do ar | `CONTAINER` | `full` |
| `fraud-service-down` | Serviço de fraude fora do ar | `CONTAINER` | `full` |
| `external-bank-timeout` | Timeout no banco externo | `NETWORK` | `full` |
| `slow-query` | Consulta lenta | `NETWORK` | `lite` |
| `redis-timeout` | Timeout no Redis | `NETWORK` | `lite` |
| `http-500` | HTTP 500 | `ENDPOINT` | `lite` |
| `high-latency` | Latência alta | `ENDPOINT` | `lite` |
| `circuit-breaker-open` | Circuit breaker aberto | `ENDPOINT` | `full` |
| `notification-failure` | Falha na notificação | `JVM` | `full` |
| `memory-leak` | Vazamento de memória | `JVM` | `lite` |
| `cpu-spike` | Pico de CPU | `JVM` | `lite` |
| `thread-exhaustion` | Esgotamento de threads | `JVM` | `lite` |
| `connection-pool` | Pool de conexões esgotado | `JVM` | `lite` |
| `deadlock` | Deadlock | `JVM` | `lite` |
| `consumer-lag` | Atraso no consumidor | `JVM` | `full` |
| `retry-storm` | Tempestade de retentativas | `JVM` | `full` |
| `dlq-growth` | Crescimento da DLQ | `JVM` | `full` |
| `packet-loss` | Perda de pacotes | `NETWORK` | `full` |
| `network-delay` | Atraso de rede | `NETWORK` | `full` |

As imagens do Pumba são `gaiaadm/pumba:1.6.0` e `nicolaka/netshoot:v0.13`, configuráveis em
`ops.pumba.image` e `ops.pumba.tc-image`.

`packet-loss` e `network-delay` expiram em 10 minutos se você não escolher outra duração. O Pumba desfaz a regra no fim do
prazo mesmo com o ops-control fora do ar, e o ops-control corrige a falha expirada mesmo que o Pumba tenha morrido. Ao
corrigir, o ops-control confere a rede do transfer-service e apaga a regra que tiver sobrado. Se ela continuar lá, a falha
aparece como `FAILED` e pode ser corrigida de novo, em vez de aparecer como recuperada.

### Teste ponta a ponta do catálogo

`make chaos-e2e` (equivale a `scripts/chaos-e2e.sh full`) injeta cada falha disponível e verifica o
ciclo completo: espera o sinal da falha aparecer (até 120 s), corrige, e espera o evento
`fault.recovered` (até 180 s). Os sinais de cada falha ficam em `scripts/chaos-signals.json`. Para
rodar só algumas falhas, use `ONLY` com ids separados por vírgula, por exemplo
`ONLY=database-down,redis-down scripts/chaos-e2e.sh lite`. Pelo runner, sem nada instalado: veja "Rodar os testes em qualquer sistema". Pré-requisitos no host: `curl`, `jq`,
`awk`, `docker compose` e a stack já no ar.

Cada falha imprime `OK`, `FAIL` ou `SKIP`; o código de saída é 1 se houver algum `FAIL`. `SKIP` não
é erro: a falha está indisponível no ambiente (`packet-loss` e `network-delay` precisam do módulo
`sch_netem` do kernel, que a sandbox de nuvem não tem, mas o Docker Desktop e o WSL2 têm) ou é do
perfil full rodando em lite.

Última execução (sandbox de nuvem, perfil full): **20 OK, 0 FAIL, 2 SKIP** (`packet-loss` e `network-delay`).

## Operação (Fase 3)

Quatro telas novas na mesma UI, <http://localhost:8000>:

- **Mission Control** (`#/mission`, tela inicial): saúde de cada componente do perfil, taxa de requisições,
  erros, latência p99, CPU, memória e alertas do Prometheus.
- **Load Generator** (`#/load`): gera tráfego pelo api-gateway com resultados ao vivo.
- **Developer Portal** (`#/portal`): links para o Swagger e o OpenAPI de cada serviço.
- **Trace Explorer** (`#/traces`): abre a busca de traces, ou um trace pelo ID, no Grafana (<http://localhost:3000>).

### Limites do Load Generator

| Campo | Limite |
|-------|--------|
| Requisições por segundo | 200 (pico: 300) |
| Usuários simulados | 200 |
| Duração | 10 s a 1 h |
| Latência de base | 5000 ms |
| Erros (cada percentual) | 50% |

Só uma carga roda por vez. A latência e os erros de base usam as mesmas regras de endpoint do Chaos Center e saem quando
a carga termina ou é parada. Medido na sandbox de nuvem, perfil full: 200 req/s com picos de 300,
sem resposta 5xx (p99 de 0,5 a 1,4 s). Numa máquina mais fraca, a própria carga pode saturar a stack antes disso.

**Traces sob carga alta:** o coletor decide quais traces guardar cerca de 10 s depois do início de cada um, então um trace
leva de 10 a 20 s para aparecer no Trace Explorer. Com pouca carga ele guarda todos. Acima de uns 1500 spans por segundo,
guarda os traces com erro, os que passam de 1 s e 20% do resto (`tail_sampling` em `infra/otel-collector/config.yaml`).
Se ainda assim houver mais de 1200 traces abertos, o Tempo recusa os novos, inteiros, para caber na memória
(`max_traces_per_user` em `infra/tempo/tempo.yaml`). Medido na sandbox de nuvem, perfil full, com requisições de trace
conhecido enviadas durante a carga:

| Carga | Traces encontrados | Pico de memória do Tempo | Pico do coletor |
|-------|--------------------|--------------------------|-----------------|
| 20 req/s | 60 de 60 | 314 MiB | 62 MiB |
| 50 req/s | 38 de 40 | 274 MiB | 86 MiB |
| 200 req/s, picos de 300 | 32 de 50 | 334 MiB | 136 MiB |

Num teste anterior com 10% de erros a 200 req/s, os 11 traces com erro procurados foram encontrados.

O dashboard de tracing do Grafana conta só os traces guardados, então sob carga alta ele mostra menos chamadas e uma
proporção maior de erros do que a real. Os outros dashboards usam as métricas dos serviços e não mudam.

`make ops-e2e` (ou `scripts/ops-e2e.sh lite`) testa tudo isso com a stack no ar.

## Verificação ponta a ponta

Pré-requisitos: `curl`, `jq` e `docker compose` no host; a stack já no ar.

```bash
make up && scripts/smoke-e2e.sh full                 # perfil completo
make down && make up-lite && scripts/smoke-e2e.sh lite
scripts/measure-memory.sh full                       # ~2 min de carga leve + docker stats
scripts/measure-memory.sh lite
make ops-e2e                                        # telas de operação (perfil full)
make chaos-e2e                                      # catálogo de falhas (perfil full)
scripts/test-scripts.sh                              # testa os próprios scripts (sem docker)
```

`DRY_RUN=1` imprime os comandos sem executá-los.

**Smoke:** cada verificação imprime `OK <nome>`, `FAIL <nome>: motivo` ou `SKIP <nome>`; o código de
saída é 1 se houver algum `FAIL`. Verifica: trace completo no Tempo (o script envia um `traceparent`
próprio, pois o gateway não expõe o traceId), logs no Loki com `traceId`/`requestId`/`userId` nos
serviços a jusante, `bankfake_transfers_total` incrementada, `/v3/api-docs` dos 6 serviços
(no `lite`, só dos 3 existentes) e mensagem malformada chegando em `transfer-events.DLQ` (só `full`).
Traces, logs e métricas levam alguns segundos para aparecer; o script faz polling por até ~40 s.

**Memória:** `measure-memory.sh` soma o uso de `docker stats` (containers `bankfake-*`) e sai com 1 se o
total passar de 5,6 GB (`full`) ou 3,5 GB (`lite`). Os "GB" do orçamento são tratados como GiB
(5,6 × 1024 = 5734,4 MiB e 3,5 × 1024 = 3584 MiB), a mesma base binária do `docker stats`.

Orçamento por `mem_limit` (teto configurado no Compose, não uso real): **full = 5714 MiB** (alvo 5734),
**lite = 3584 MiB** (alvo 3584). Composição: dados 320 (postgres 208, redis 64, toxiproxy 48);
serviços Java: account e transfer 512 cada, api-gateway 400, os outros 448 cada (2768 no full, 1424 no lite);
kafka 604 e banco externo simulado 150
(só full); observabilidade 1536 no full / 1504 no lite (collector 256, tempo 512, loki/prometheus 256 cada,
grafana 160, exporters 32 cada: 3 no full, 2 no lite); plano de controle 336 nos dois perfis (ops-control 320 e ops-center 16).

Valores medidos numa sandbox Linux na nuvem, em 2026-12-30 (`docker stats` após 60 s de carga leve; no full, a stack
já tinha passado por cargas de até 300 req/s):

| Perfil | Total medido (MiB) | Limite (MiB) | Maior consumidor | Data |
|--------|--------------------|--------------|------------------|------|
| full   | 4158,1             | 5734,4       | account-service (475,7) | 2026-12-30 |
| lite   | 2161,4             | 3584,0       | account-service (462,0) | 2026-12-30 |

Esses números são de uma sandbox Linux. No Docker Desktop (Windows ou macOS) ou no WSL2 podem ser
diferentes: meça de novo com `scripts/measure-memory.sh full` e `scripts/measure-memory.sh lite`.

No full, account e transfer ficaram entre ~455 e ~475 dos 512 MiB; fraud, statement e notification, entre ~395 e ~415
dos 448 MiB; o api-gateway, em ~329 dos 400 MiB.

O `OOMKilled` pelo cgroup durante a falha `memory-leak` é esperado: é o que a falha faz, e o container
reinicia. Se um serviço sofrer OOM em outra falha (como `high-latency`), é a folga apertada conhecida
desses limites, não defeito da falha. O orçamento de 5734 MiB quase não tem folga para aumentar esses limites.
