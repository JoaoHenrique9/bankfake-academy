#!/usr/bin/env bash
# Smoke E2E do BankFake. Uso: scripts/smoke-e2e.sh [full|lite]   (padrao: full)
#
# Cria duas contas pelo gateway, faz uma transferencia e verifica:
#   (1) trace completo no Tempo (gateway, transfer, account e, no full, fraud, banco externo, consumidores)
#   (2) logs no Loki com traceId, requestId e userId corretos nos servicos a jusante (prova do baggage)
#   (3) metrica bankfake_transfers_total incrementada no Prometheus
#   (4) /v3/api-docs dos 6 servicos (lite: so os 3 que existem)
#   (5) mensagem malformada publicada no Kafka chega a transfer-events.DLQ (so full)
#
# Acesso: o Compose publica todas as portas em 127.0.0.1 (8080-8086, 3100, 3200, 9090), entao tudo
# usa curl direto no host. Apenas o Kafka (sem porta no host) usa `docker compose exec -T kafka`.
#
# traceId: o gateway nao expoe o traceId na resposta. O script gera um `traceparent` W3C proprio e o
# envia ao gateway (agente OTel com propagador tracecontext continua esse trace); assim o traceId
# e conhecido de antemao e o Tempo/Loki sao consultados por ele.
#
# Variaveis: DRY_RUN=1 (imprime os comandos sem executar), POLL_TIMEOUT (padrao 40s), READY_TIMEOUT (120s),
#            GATEWAY_URL, TEMPO_URL, LOKI_URL, PROM_URL, SWAGGER_HOST (padrao "localhost"; "service" usa o
#            nome de cada servico na rede do Compose, como no container runner).
set -euo pipefail

MODE="${1:-full}"
GATEWAY_URL="${GATEWAY_URL:-http://localhost:8080}"
TEMPO_URL="${TEMPO_URL:-http://localhost:3200}"
LOKI_URL="${LOKI_URL:-http://localhost:3100}"
PROM_URL="${PROM_URL:-http://localhost:9090}"
POLL_TIMEOUT="${POLL_TIMEOUT:-40}"
POLL_INTERVAL="${POLL_INTERVAL:-2}"
READY_TIMEOUT="${READY_TIMEOUT:-120}"
DRY_RUN="${DRY_RUN:-0}"
SWAGGER_HOST="${SWAGGER_HOST:-localhost}"

PASS=0
FAILS=0
SKIPS=0

ok()   { PASS=$((PASS + 1)); echo "OK   $1"; }
fail() { FAILS=$((FAILS + 1)); echo "FAIL $1: $2"; }
skip() { SKIPS=$((SKIPS + 1)); echo "SKIP $1${2:+ ($2)}"; }

# poll TIMEOUT INTERVAL cmd...: repete cmd ate sair com 0 ou estourar TIMEOUT (sempre tenta ao menos 1 vez).
poll() {
  local timeout="$1" interval="$2"
  shift 2
  local start=$SECONDS
  while true; do
    if "$@"; then return 0; fi
    if (( SECONDS - start >= timeout )); then return 1; fi
    sleep "$interval"
  done
}

hex() { od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'; }

setup_dry_run() {
  POLL_TIMEOUT=0
  READY_TIMEOUT=0
  curl() { echo "DRY curl $*" >&2; echo '{}'; }
  docker() { echo "DRY docker $*" >&2; echo 'DRY'; }
}

check_deps() {
  [ "$DRY_RUN" = "1" ] && return 0
  local missing=()
  for bin in curl jq docker; do
    command -v "$bin" >/dev/null 2>&1 || missing+=("$bin")
  done
  if [ "${#missing[@]}" -gt 0 ]; then
    echo "Dependencias ausentes: ${missing[*]}" >&2
    exit 2
  fi
  if [ "$DRY_RUN" != "1" ] && [ "$MODE" = "full" ] && ! docker compose version >/dev/null 2>&1; then
    echo "docker compose indisponivel" >&2
    exit 2
  fi
}

# --- helpers HTTP -----------------------------------------------------------------------------

http_code() { curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$1" 2>/dev/null || echo 000; }

gateway_ready() { [ "$(http_code "$GATEWAY_URL/actuator/health")" = "200" ] || [ "$DRY_RUN" = "1" ]; }

prom_value() { # $1 = expressao PromQL; imprime o valor (0 se vazio)
  local v
  v=$(curl -s --max-time 10 -G "$PROM_URL/api/v1/query" --data-urlencode "query=$1" 2>/dev/null \
      | jq -r '.data.result[0].value[1] // "0"' 2>/dev/null) || v=0
  echo "${v:-0}"
}

# --- check 1: trace no Tempo ------------------------------------------------------------------

TRACE_JSON=""
fetch_trace() {
  TRACE_JSON=$(curl -s --max-time 10 "$TEMPO_URL/api/traces/$TRACE_ID" 2>/dev/null) || TRACE_JSON=""
}

trace_services() { # servicos presentes no trace (um por linha)
  jq -r '(.batches // .resourceSpans // .trace.resourceSpans // [])[]
         | .resource.attributes[]? | select(.key=="service.name") | .value.stringValue' <<<"$TRACE_JSON" 2>/dev/null | sort -u
}

missing_services() {
  local have svc out=()
  have=$(trace_services)
  for svc in "${REQUIRED_SERVICES[@]}"; do
    grep -qx "$svc" <<<"$have" || out+=("$svc")
  done
  echo "${out[*]:-}"
}

trace_complete() { fetch_trace; [ -z "$(missing_services)" ]; }

# Span do transfer-service chamando o banco externo (Toxiproxy :18086 -> mock): cliente HTTP com porta 18086.
trace_has_external_bank() {
  fetch_trace
  jq -e '[(.batches // .resourceSpans // .trace.resourceSpans // [])[]
          | .scopeSpans[]?.spans[]? | .attributes[]?
          | select((.key=="server.port" and ((.value.intValue|tostring)=="18086"))
                   or (.key=="url.full" and ((.value.stringValue // "")|test(":18086")))
                   or (.key=="http.url" and ((.value.stringValue // "")|test(":18086"))))] | length > 0' \
    <<<"$TRACE_JSON" >/dev/null 2>&1
}

check_trace() {
  if poll "$POLL_TIMEOUT" "$POLL_INTERVAL" trace_complete; then
    ok "trace completo no Tempo ($TRACE_ID): ${REQUIRED_SERVICES[*]}"
  else
    fail "trace completo no Tempo ($TRACE_ID)" "servicos ausentes: $(missing_services | sed 's/^$/(trace nao encontrado)/')"
  fi
  if [ "$MODE" = "full" ]; then
    if poll "$POLL_TIMEOUT" "$POLL_INTERVAL" trace_has_external_bank; then
      ok "span do banco externo no trace"
    else
      fail "span do banco externo no trace" "nenhum span de cliente HTTP para a porta 18086 (transferencia interbank)"
    fi
  else
    skip "span do banco externo no trace" "lite"
  fi
}

# --- check 2: logs no Loki --------------------------------------------------------------------

loki_count() { # $1 = query LogQL; imprime o numero de linhas retornadas
  local start end
  end=$(( $(date +%s) + 60 ))
  start=$(( end - 900 ))
  curl -s --max-time 15 -G "$LOKI_URL/loki/api/v1/query_range" \
      --data-urlencode "query=$1" --data-urlencode "start=${start}000000000" \
      --data-urlencode "end=${end}000000000" --data-urlencode "limit=20" 2>/dev/null \
    | jq -r '[.data.result[]?.values[]?] | length' 2>/dev/null || echo 0
}

# Logs chegam ao Loki por OTLP (appender logback do agente OTel): corpo = mensagem; trace_id, requestId e
# userId (MDC, via OTEL_INSTRUMENTATION_LOGBACK_APPENDER_EXPERIMENTAL_CAPTURE_MDC_ATTRIBUTES) sao
# metadados estruturados, filtraveis como labels. (O corpo JSON existe so no stdout do container.)
loki_has_context() { # $1 = servico
  local n
  n=$(loki_count "{service_name=\"$1\"} | requestId=\"$REQUEST_ID\" | userId=\"$USER_HDR\" | trace_id=\"$TRACE_ID\"")
  [ "${n:-0}" -gt 0 ]
}

check_logs() {
  local svc
  for svc in "${LOG_SERVICES[@]}"; do
    if poll "$POLL_TIMEOUT" "$POLL_INTERVAL" loki_has_context "$svc"; then
      ok "logs Loki em $svc com traceId/requestId/userId corretos"
    else
      local any
      any=$(loki_count "{service_name=\"$svc\"} | trace_id=\"$TRACE_ID\"")
      if [ "${any:-0}" -gt 0 ]; then
        fail "logs Loki em $svc" "ha logs do trace, mas sem requestId/userId corretos (baggage nao chegou ao MDC/atributos OTLP?)"
      else
        fail "logs Loki em $svc" "nenhuma linha com requestId=$REQUEST_ID, userId=$USER_HDR e traceId=$TRACE_ID"
      fi
    fi
  done
}

# --- check 3: metrica -------------------------------------------------------------------------

transfers_increased() {
  local now
  now=$(prom_value 'sum(bankfake_transfers_total)')
  awk -v a="$now" -v b="$TRANSFERS_BEFORE" 'BEGIN { exit !(a + 0 > b + 0) }'
}

check_metric() {
  if poll "$POLL_TIMEOUT" "$POLL_INTERVAL" transfers_increased; then
    ok "metrica bankfake_transfers_total incrementada (antes=$TRANSFERS_BEFORE, depois=$(prom_value 'sum(bankfake_transfers_total)'))"
  else
    fail "metrica bankfake_transfers_total" "sem incremento a partir de $TRANSFERS_BEFORE (scrape a cada 15 s)"
  fi
}

# --- check 4: swagger -------------------------------------------------------------------------

check_swagger() {
  local entry name port code host
  for entry in api-gateway:8080 account-service:8081 transfer-service:8082 fraud-service:8083 \
               statement-service:8084 notification-service:8085; do
    name="${entry%%:*}"
    port="${entry##*:}"
    if [ "$MODE" = "lite" ] && [ "$port" -ge 8083 ]; then
      skip "swagger $name" "lite"
      continue
    fi
    if [ "$SWAGGER_HOST" = "service" ]; then host="$name"; else host="$SWAGGER_HOST"; fi
    code=$(http_code "http://$host:$port/v3/api-docs")
    if [ "$code" = "200" ] || [ "$DRY_RUN" = "1" ]; then
      ok "swagger $name (:$port/v3/api-docs)"
    else
      fail "swagger $name" "GET :$port/v3/api-docs retornou $code"
    fi
  done
}

# --- check 5: DLQ -----------------------------------------------------------------------------

dlq_has_marker() {
  local out
  out=$(docker compose exec -T -e KAFKA_HEAP_OPTS='-Xmx128m -Xms32m' kafka /opt/kafka/bin/kafka-console-consumer.sh \
        --bootstrap-server kafka:9092 --topic transfer-events.DLQ --from-beginning --timeout-ms 15000 2>/dev/null) || true
  grep -qF "$DLQ_MARKER" <<<"$out"
}

check_dlq() {
  if [ "$MODE" = "lite" ]; then
    skip "mensagem malformada chega a transfer-events.DLQ" "lite (sem Kafka)"
    return
  fi
  DLQ_MARKER="not-json-$(hex 6)"
  if ! printf '%s\n' "$DLQ_MARKER" | docker compose exec -T -e KAFKA_HEAP_OPTS='-Xmx128m -Xms32m' kafka \
        /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server kafka:9092 --topic transfer-events >/dev/null 2>&1; then
    fail "mensagem malformada chega a transfer-events.DLQ" "falha ao publicar em transfer-events (servico kafka no ar?)"
    return
  fi
  if poll "$POLL_TIMEOUT" 1 dlq_has_marker; then
    ok "mensagem malformada ($DLQ_MARKER) chegou a transfer-events.DLQ"
  else
    fail "mensagem malformada chega a transfer-events.DLQ" "marcador $DLQ_MARKER nao apareceu na DLQ"
  fi
}

# --- fluxo principal --------------------------------------------------------------------------

api_post() { # $1 = path, $2 = corpo JSON; imprime corpo e, na ultima linha, o codigo HTTP
  curl -s --max-time 20 -w '\n%{http_code}' -X POST "$GATEWAY_URL$1" \
    -H 'Content-Type: application/json' -H "X-User-Id: $USER_HDR" -H "X-Request-Id: $REQUEST_ID" \
    -H "traceparent: 00-$TRACE_ID-$SPAN_ID-01" -d "$2"
}

main() {
  case "$MODE" in full|lite) ;; *) echo "Uso: $0 [full|lite]" >&2; exit 2 ;; esac
  [ "$DRY_RUN" = "1" ] && setup_dry_run
  check_deps

  if [ "$MODE" = "full" ]; then
    REQUIRED_SERVICES=(api-gateway transfer-service account-service fraud-service notification-service statement-service)
    LOG_SERVICES=(transfer-service account-service fraud-service)
  else
    REQUIRED_SERVICES=(api-gateway transfer-service account-service)
    LOG_SERVICES=(transfer-service account-service)
  fi

  echo "Aguardando o gateway ($GATEWAY_URL/actuator/health, ate ${READY_TIMEOUT}s)..."
  if ! poll "$READY_TIMEOUT" 3 gateway_ready; then
    fail "gateway pronto" "sem 200 em /actuator/health apos ${READY_TIMEOUT}s"
    echo "Resumo: $PASS OK, $FAILS FAIL, $SKIPS SKIP"
    exit 1
  fi
  ok "gateway pronto"

  TRACE_ID=$(hex 16)
  SPAN_ID=$(hex 8)
  REQUEST_ID="smoke-$(hex 6)"
  USER_HDR="smoke-user-$(hex 4)"
  TRANSFERS_BEFORE=$(prom_value 'sum(bankfake_transfers_total)')

  local interbank=false
  [ "$MODE" = "full" ] && interbank=true

  # contas e transferencia (todas com o mesmo traceparent/X-Request-Id/X-User-Id)
  local r1 r2 code1 code2 acc1 acc2
  r1=$(api_post /api/accounts "{\"ownerUserId\":\"$USER_HDR\",\"initialBalance\":1000.00}") || r1=$'\n000'
  r2=$(api_post /api/accounts "{\"ownerUserId\":\"$USER_HDR-b\",\"initialBalance\":50.00}") || r2=$'\n000'
  code1=$(tail -n1 <<<"$r1"); code2=$(tail -n1 <<<"$r2")
  acc1=$(sed '$d' <<<"$r1" | jq -r '.id // empty' 2>/dev/null || true)
  acc2=$(sed '$d' <<<"$r2" | jq -r '.id // empty' 2>/dev/null || true)
  if [ "$DRY_RUN" = "1" ]; then acc1=dry-1; acc2=dry-2; code1=201; code2=201; fi
  if [ "$code1" != "201" ] || [ "$code2" != "201" ] || [ -z "$acc1" ] || [ -z "$acc2" ]; then
    fail "criar duas contas via gateway" "HTTP $code1/$code2, ids='$acc1','$acc2'"
    echo "Resumo: $PASS OK, $FAILS FAIL, $SKIPS SKIP"
    exit 1
  fi
  ok "criar duas contas via gateway ($acc1, $acc2)"

  local rt codet bodyt status hdr
  hdr=$(mktemp)
  rt=$(curl -s --max-time 30 -D "$hdr" -w '\n%{http_code}' -X POST "$GATEWAY_URL/api/transfers" \
        -H 'Content-Type: application/json' -H "X-User-Id: $USER_HDR" -H "X-Request-Id: $REQUEST_ID" \
        -H "traceparent: 00-$TRACE_ID-$SPAN_ID-01" \
        -d "{\"fromAccountId\":\"$acc1\",\"toAccountId\":\"$acc2\",\"amount\":10.00,\"interbank\":$interbank}") || rt=$'\n000'
  codet=$(tail -n1 <<<"$rt")
  bodyt=$(sed '$d' <<<"$rt")
  status=$(jq -r '.status // empty' <<<"$bodyt" 2>/dev/null || true)
  local echoed
  echoed=$(grep -i '^x-request-id:' "$hdr" 2>/dev/null | tr -d '\r' | awk '{print $2}' || true)
  rm -f "$hdr"
  [ "$DRY_RUN" = "1" ] && { codet=201; status=COMPLETED; echoed=$REQUEST_ID; }
  if [ "$codet" = "201" ] && [ "$status" = "COMPLETED" ]; then
    ok "transferencia via gateway (status COMPLETED)"
  else
    fail "transferencia via gateway" "HTTP $codet, status='$status' (esperado 201/COMPLETED)"
  fi
  if [ "$echoed" = "$REQUEST_ID" ]; then
    ok "gateway devolve X-Request-Id"
  else
    fail "gateway devolve X-Request-Id" "esperado $REQUEST_ID, recebido '${echoed}'"
  fi

  check_trace
  check_logs
  check_metric
  check_swagger
  check_dlq

  echo "Resumo ($MODE): $PASS OK, $FAILS FAIL, $SKIPS SKIP"
  if [ "$DRY_RUN" = "1" ]; then echo "(DRY_RUN: nada foi executado de verdade)"; exit 0; fi
  [ "$FAILS" -eq 0 ]
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main
fi
