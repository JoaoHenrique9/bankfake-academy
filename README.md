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

Os scripts em `scripts/` são bash: use **Git Bash** ou **WSL**, com `jq` e `curl` instalados.
`make` é opcional; no PowerShell use diretamente o Docker Compose:

```powershell
docker compose --profile full up -d --build                          # completo
docker compose --env-file .env.lite --profile lite up -d --build     # lite
docker compose --profile '*' down                                    # derruba tudo
```

O perfil lite precisa de `BANKFAKE_PROFILE=lite` (o transfer-service o usa para ignorar
fraude/Kafka/banco externo). O `.env.lite` já define isso e `COMPOSE_PROJECT_NAME=bankfake`
(os containers se chamam `bankfake-*`). Alternativa sem `--env-file`:
`$env:BANKFAKE_PROFILE="lite"` (PowerShell) ou `export BANKFAKE_PROFILE=lite` (bash).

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

## Verificação ponta a ponta

Pré-requisitos: `curl`, `jq` e `docker compose` no host; a stack já no ar.

```bash
make up && scripts/smoke-e2e.sh full                 # perfil completo
make down && make up-lite && scripts/smoke-e2e.sh lite
scripts/measure-memory.sh full                       # ~2 min de carga leve + docker stats
scripts/measure-memory.sh lite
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
total passar de 5,3 GB (`full`) ou 3,2 GB (`lite`). Os "GB" do orçamento são tratados como GiB
(5,3 × 1024 = 5427,2 MiB e 3,2 × 1024 = 3276,8 MiB), a mesma base binária do `docker stats`.

Orçamento por `mem_limit` (teto configurado no Compose, não uso real): **full = 5250 MiB** (alvo 5300),
**lite = 3024 MiB** (alvo 3200). Composição: dados 272 (postgres 160, redis 64, toxiproxy 48);
serviços Java 448 cada (6 no full = 2688; 3 no lite = 1344); kafka 700 e banco externo simulado 150
(só full); observabilidade 1120 no full / 1088 no lite (collector 96, tempo/loki/prometheus 256 cada,
grafana 160, exporters 32 cada: 3 no full, 2 no lite); ops-control 320 (ambos; o ops-center, 16, entra na Task 10).

Valores medidos (preencher após rodar nos dois perfis):

| Perfil | Total medido (MiB) | Limite (MiB) | Maior consumidor | Data |
|--------|--------------------|--------------|------------------|------|
| full   | a medir            | 5427,2       | a medir          | a medir |
| lite   | a medir            | 3276,8       | a medir          | a medir |
