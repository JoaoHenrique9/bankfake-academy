#!/usr/bin/env bash
# E2E do catalogo de falhas do BankFake. Uso: scripts/chaos-e2e.sh [full|lite]   (padrao: full)
#
# Para cada falha do catalogo do ops-control (GET /api/faults/catalog):
#   1. gera trafego de fundo (~5 req/s) pelo gateway durante toda a execucao;
#   2. injeta a falha (POST /api/faults);
#   3. espera o SINAL definido em scripts/chaos-signals.json (Prometheus ou Loki), ate SIGNAL_TIMEOUT s;
#   4. corrige (DELETE /api/faults/{id});
#   5. espera a recuperacao verificada pelo ops-control, ate RECOVERY_TIMEOUT s;
#   6. imprime OK ou FAIL com o tempo de cada etapa.
#
# Falhas com available=false no catalogo (ex.: packet-loss/network-delay sem sch_netem no kernel) e, no
# modo lite, falhas com minProfile=full imprimem `SKIP <id>: <motivo>` (nao contam como OK nem FAIL).
#
# Recuperacao: o script mantem UMA conexao SSE (GET /api/events) gravando num arquivo e espera la o
# evento `fault.recovered` do id injetado. Escolha deliberada em vez de poll em /api/faults/active:
# uma falha RECOVERED e uma RECOVERY_TIMEOUT somem as duas da lista de ativas, entao o poll nao
# distingue sucesso de timeout; o SSE distingue (fault.recovered x fault.recovery_timeout x
# fault.failed). Se a conexao SSE cair, o script a reabre; sem evento ate RECOVERY_TIMEOUT, e FAIL.
#
# Sinais (scripts/chaos-signals.json), por faultId:
#   {"type":"prom-gauge",   "query":"<PromQL>", "op":">", "threshold":N}  valor atual compara com o limiar
#   {"type":"prom-counter", "query":"<PromQL>", "threshold":N}           (valor - valor antes da injecao) > N
#   {"type":"loki-count",   "query":"<LogQL>",  "threshold":N}           linhas desde a injecao > N
#   {"type":"none"}                                                      sem sinal (ex.: success)
#   {"type":"any","of":[<sinal>,...]}                                    o primeiro que aparecer
# Campos opcionais: "params" (sobrescreve os padroes do catalogo), "durationSeconds", "profile"
# (lite|full, so usado no DRY_RUN, que nao tem catalogo real).
#
# Variaveis: DRY_RUN=1 (imprime os comandos sem executar), ONLY=id1,id2 (so essas falhas),
#   SIGNAL_TIMEOUT (120s), RECOVERY_TIMEOUT (180s), SIGNAL_INTERVAL (5s), SETTLE (20s, pausa entre
#   falhas), TRAFFIC_RPS (5), OPS_URL, GATEWAY_URL, PROM_URL, LOKI_URL, SIGNALS_FILE.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODE="${1:-full}"
OPS_URL="${OPS_URL:-http://localhost:8090}"
GATEWAY_URL="${GATEWAY_URL:-http://localhost:8080}"
PROM_URL="${PROM_URL:-http://localhost:9090}"
LOKI_URL="${LOKI_URL:-http://localhost:3100}"
SIGNALS_FILE="${SIGNALS_FILE:-$SCRIPT_DIR/chaos-signals.json}"
SIGNAL_TIMEOUT="${SIGNAL_TIMEOUT:-120}"
RECOVERY_TIMEOUT="${RECOVERY_TIMEOUT:-180}"
SIGNAL_INTERVAL="${SIGNAL_INTERVAL:-5}"
SETTLE="${SETTLE:-20}"
TRAFFIC_RPS="${TRAFFIC_RPS:-5}"
ONLY="${ONLY:-}"
DRY_RUN="${DRY_RUN:-0}"

PASS=0
FAILS=0
SKIPS=0
TRAFFIC_PID=""
SSE_PID=""
WORK_DIR=""
SSE_FILE=""
FAULT_INJECTED=0 # 1 depois da primeira injecao e ate o DELETE /api/faults final: cleanup deve reverter
CLEANED=0

ok()   { PASS=$((PASS + 1)); echo "OK   $1"; }
fail() { FAILS=$((FAILS + 1)); echo "FAIL $1: $2"; }
skip() { SKIPS=$((SKIPS + 1)); echo "SKIP $1${2:+: $2}"; }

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

setup_dry_run() {
  SIGNAL_TIMEOUT=0
  RECOVERY_TIMEOUT=0
  SETTLE=0
  curl() { echo "DRY curl $*" >&2; echo '{}'; }
  docker() { echo "DRY docker $*" >&2; echo 'DRY'; }
}

check_deps() {
  [ "$DRY_RUN" = "1" ] && return 0
  local missing=() bin
  for bin in curl jq awk; do
    command -v "$bin" >/dev/null 2>&1 || missing+=("$bin")
  done
  if [ "${#missing[@]}" -gt 0 ]; then
    echo "Dependencias ausentes: ${missing[*]}" >&2
    exit 2
  fi
}

# Roda no EXIT (inclusive o que o `exit` de on_signal dispara). Idempotente: so age na 1a chamada.
# Se o script foi interrompido com uma falha injetada, reverte tudo no ops-control antes de sair.
cleanup() {
  [ "$CLEANED" = 1 ] && return 0
  CLEANED=1
  if [ "$FAULT_INJECTED" = 1 ] && [ "$DRY_RUN" != "1" ]; then
    echo "Revertendo falhas injetadas (DELETE $OPS_URL/api/faults)..." >&2
    curl -s --max-time 30 -o /dev/null -X DELETE "$OPS_URL/api/faults" || true
    FAULT_INJECTED=0
  fi
  [ -n "$TRAFFIC_PID" ] && kill "$TRAFFIC_PID" 2>/dev/null || true
  [ -n "$SSE_PID" ] && kill "$SSE_PID" 2>/dev/null || true
  [ -n "$WORK_DIR" ] && rm -rf "$WORK_DIR"
  return 0
}

on_signal() { # $1 = codigo de saida (128 + sinal); o EXIT trap faz a limpeza
  echo "Interrompido: limpando antes de sair" >&2
  exit "$1"
}

# --- consultas ---------------------------------------------------------------------------------

prom_value() { # $1 = PromQL; imprime o valor do 1o resultado, ou vazio se nao ha serie
  curl -s --max-time 10 -G "$PROM_URL/api/v1/query" --data-urlencode "query=$1" 2>/dev/null \
    | jq -r '.data.result[0].value[1] // empty' 2>/dev/null || true
}

loki_count() { # $1 = LogQL, $2 = inicio (epoch s); imprime o numero de linhas desde o inicio
  local end start_ns
  end=$(( $(date +%s) + 30 ))
  start_ns="$(( $2 - 5 ))000000000"
  curl -s --max-time 15 -G "$LOKI_URL/loki/api/v1/query_range" \
      --data-urlencode "query=$1" --data-urlencode "start=$start_ns" \
      --data-urlencode "end=${end}000000000" --data-urlencode "limit=100" 2>/dev/null \
    | jq -r '[.data.result[]?.values[]?] | length' 2>/dev/null || echo 0
}

compare() { # compare VALOR OP LIMIAR
  awk -v a="$1" -v b="$3" -v op="$2" 'BEGIN {
    if (a == "") exit 1
    if (op == ">") exit !(a + 0 > b + 0)
    if (op == ">=") exit !(a + 0 >= b + 0)
    if (op == "<") exit !(a + 0 < b + 0)
    if (op == "<=") exit !(a + 0 <= b + 0)
    exit 1 }'
}

# --- sinais ------------------------------------------------------------------------------------

signal_field() { # $1 = faultId, $2 = campo jq; imprime o valor (vazio se ausente)
  jq -r --arg id "$1" ".[\$id]$2 // empty" "$SIGNALS_FILE" 2>/dev/null || true
}

# Um sinal e um objeto {type,query,op,threshold}; {"type":"any","of":[...]} aceita o primeiro que aparecer
# (ex.: memory-leak = heap > 85% OU restart do processo, porque o OOM mata a JVM antes do scrape ver 85%).
SIG_COUNT=0 SIG_START=0 SIG_LAST=""
SIG_TYPE=() SIG_QUERY=() SIG_OP=() SIG_THRESHOLD=() SIG_BASELINE=()

signal_load() { # carrega os sinais da falha $1 e mede as linhas de base (antes da injecao)
  local i row
  SIG_TYPE=(); SIG_QUERY=(); SIG_OP=(); SIG_THRESHOLD=(); SIG_BASELINE=()
  while IFS=$'\t' read -r t q o th; do
    SIG_TYPE+=("$t"); SIG_QUERY+=("$q"); SIG_OP+=("${o:->}"); SIG_THRESHOLD+=("${th:-0}"); SIG_BASELINE+=(0)
  done < <(jq -r --arg id "$1" '.[$id] | if . == null then empty else (if .type == "any" then .of[] else . end)
             | [.type, (.query // ""), (.op // ">"), ((.threshold // 0)|tostring)] | @tsv end' "$SIGNALS_FILE" 2>/dev/null)
  SIG_COUNT=${#SIG_TYPE[@]}
  for ((i = 0; i < SIG_COUNT; i++)); do
    if [ "${SIG_TYPE[$i]}" = "prom-counter" ]; then
      row=$(prom_value "${SIG_QUERY[$i]}"); SIG_BASELINE[$i]="${row:-0}"
    fi
  done
  SIG_LAST=""
  SIG_START=$(date +%s)
}

signal_seen() { # 0 quando algum sinal da falha carregada apareceu
  local i v last=()
  for ((i = 0; i < SIG_COUNT; i++)); do
    case "${SIG_TYPE[$i]}" in
      prom-gauge)
        v=$(prom_value "${SIG_QUERY[$i]}"); last+=("${v:-sem serie}")
        compare "$v" "${SIG_OP[$i]}" "${SIG_THRESHOLD[$i]}" && { SIG_LAST="${last[*]}"; return 0; } ;;
      prom-counter)
        v=$(prom_value "${SIG_QUERY[$i]}"); last+=("${v:-sem serie} (antes=${SIG_BASELINE[$i]})")
        if [ -n "$v" ] && compare "$(awk -v a="$v" -v b="${SIG_BASELINE[$i]}" 'BEGIN { print a - b }')" ">" "${SIG_THRESHOLD[$i]}"; then
          SIG_LAST="${last[*]}"; return 0
        fi ;;
      loki-count)
        v=$(loki_count "${SIG_QUERY[$i]}" "$SIG_START"); last+=("${v:-0} linhas")
        compare "${v:-0}" ">" "${SIG_THRESHOLD[$i]}" && { SIG_LAST="${last[*]}"; return 0; } ;;
    esac
  done
  SIG_LAST="${last[*]}"
  return 1
}

# --- ops-control -------------------------------------------------------------------------------

ops_catalog() {
  if [ "$DRY_RUN" = "1" ]; then # sem ops-control no DRY_RUN: o catalogo sai do proprio arquivo de sinais
    curl -s "$OPS_URL/api/faults/catalog" >/dev/null
    jq -c 'to_entries | map({id: .key, minProfile: (.value.profile // "lite"), available: true, unavailableReason: null})' "$SIGNALS_FILE"
  else
    curl -s --max-time 15 "$OPS_URL/api/faults/catalog"
  fi
}

SSE_LAST_ID=""

sse_start() {
  [ -z "$SSE_FILE" ] && return 0
  if [ "$DRY_RUN" = "1" ]; then echo "DRY curl -sN $OPS_URL/api/events >> $SSE_FILE" >&2; return 0; fi
  curl -sN "$OPS_URL/api/events" >> "$SSE_FILE" 2>/dev/null &
  SSE_PID=$!
}

sse_ensure() { # reabre a conexao SSE se ela caiu
  [ "$DRY_RUN" = "1" ] && return 0
  if [ -z "$SSE_PID" ] || ! kill -0 "$SSE_PID" 2>/dev/null; then sse_start; sleep 1; fi
}

sse_event_for() { # $1 = nome do evento, $2 = id; 0 se o evento chegou para esse id
  # formato SSE: "event:<nome>" e, na linha seguinte, "data:{...\"id\":\"<id>\"...}"
  grep -A2 -E "^event: ?$1\$" "$SSE_FILE" 2>/dev/null | grep -qF "\"id\":\"$2\""
}

recovery_outcome() { # $1 = id; imprime recovered|timeout|failed, ou nada se ainda indefinido
  sse_ensure
  if sse_event_for fault.recovered "$1"; then echo recovered
  elif sse_event_for fault.recovery_timeout "$1"; then echo timeout
  elif sse_event_for fault.failed "$1"; then echo failed
  fi
}

failing_checks() { # $1 = id; imprime as verificacoes de recuperacao que falharam no ultimo evento do id
  grep -F "\"id\":\"$1\"" "$SSE_FILE" 2>/dev/null | tail -n1 | sed 's/^data: *//' \
    | jq -r '[.recovery.checks[]? | select(.ok == false) | "\(.name)=\(.value)"] | join(", ")' 2>/dev/null || true
}

wait_recovery() { # $1 = id; define RECOVERY_RESULT
  local start=$SECONDS out=""
  RECOVERY_RESULT="timeout"
  if [ "$DRY_RUN" = "1" ]; then RECOVERY_RESULT="recovered"; return 0; fi
  while true; do
    out=$(recovery_outcome "$1")
    if [ -n "$out" ]; then RECOVERY_RESULT="$out"; return 0; fi
    if (( SECONDS - start >= RECOVERY_TIMEOUT )); then RECOVERY_RESULT="sem evento em ${RECOVERY_TIMEOUT}s"; return 0; fi
    sleep 2
  done
}

# --- trafego de fundo --------------------------------------------------------------------------

api() { # api METODO PATH CORPO: chamada fire-and-forget pelo gateway (so o trafego importa)
  curl -s -o /dev/null --max-time 10 -X "$1" "$GATEWAY_URL$2" -H 'Content-Type: application/json' \
    -H 'X-User-Id: chaos-e2e' ${3:+-d "$3"} >/dev/null 2>&1 || true
}

create_account() { # imprime o id da conta criada
  curl -s --max-time 15 -X POST "$GATEWAY_URL/api/accounts" -H 'Content-Type: application/json' \
    -H 'X-User-Id: chaos-e2e' -d '{"ownerUserId":"chaos-e2e","initialBalance":1000000.00}' 2>/dev/null \
    | jq -r '.id // empty' 2>/dev/null || true
}

traffic_loop() { # $1 = conta A, $2 = conta B; ~TRAFFIC_RPS req/s: 2 saldos para cada transferencia
  local a="$1" b="$2" n=0 interbank pause
  pause=$(awk -v r="$TRAFFIC_RPS" 'BEGIN { printf "%.3f", 1 / r }')
  while true; do
    n=$((n + 1))
    case $((n % 3)) in
      0)
        interbank=false
        [ "$MODE" = "full" ] && [ $((n % 2)) -eq 0 ] && interbank=true
        api POST /api/transfers "{\"fromAccountId\":\"$a\",\"toAccountId\":\"$b\",\"amount\":1.00,\"interbank\":$interbank}" & ;;
      1) api GET "/api/accounts/$a" & ;;
      2) api GET "/api/accounts/$b" & ;;
    esac
    sleep "$pause"
  done
}

start_traffic() {
  if [ "$DRY_RUN" = "1" ]; then
    echo "DRY trafego de fundo: ${TRAFFIC_RPS} req/s (POST /api/transfers, GET /api/accounts/{id}) via $GATEWAY_URL" >&2
    api POST /api/transfers '{}'
    return 0
  fi
  local a b
  a=$(create_account); b=$(create_account)
  if [ -z "$a" ] || [ -z "$b" ]; then
    echo "FAIL nao foi possivel criar as contas do trafego de fundo pelo gateway ($GATEWAY_URL)" >&2
    exit 1
  fi
  traffic_loop "$a" "$b" >/dev/null 2>&1 &
  TRAFFIC_PID=$!
}

# --- uma falha ---------------------------------------------------------------------------------

run_fault() { # $1 = faultId
  local id="$1" params duration body resp code active_id t0 t_inject t_signal t_recover sig_ok=0
  params=$(jq -c --arg id "$id" '.[$id].params // {}' "$SIGNALS_FILE")
  duration=$(signal_field "$id" .durationSeconds)
  body=$(jq -nc --arg id "$id" --argjson p "$params" --arg d "${duration:-}" \
        '{faultId: $id, params: $p} + (if $d == "" then {} else {durationSeconds: ($d|tonumber)} end)')

  signal_load "$id"
  if [ "$SIG_COUNT" -eq 0 ]; then
    fail "$id" "sem entrada em $(basename "$SIGNALS_FILE")"
    return 0
  fi

  t0=$SECONDS
  FAULT_INJECTED=1 # marca antes do POST: uma interrupcao durante a injecao tambem reverte
  resp=$(curl -s --max-time 60 -w '\n%{http_code}' -X POST "$OPS_URL/api/faults" \
         -H 'Content-Type: application/json' -d "$body") || resp=$'\n000'
  code=$(tail -n1 <<<"$resp")
  active_id=$(sed '$d' <<<"$resp" | jq -r '.id // empty' 2>/dev/null || true)
  if [ "$DRY_RUN" = "1" ]; then code=201; active_id="dry-$id"; fi
  t_inject=$((SECONDS - t0))
  if [ "$code" != "201" ] || [ -z "$active_id" ]; then
    fail "$id" "injecao retornou HTTP $code: $(sed '$d' <<<"$resp" | head -c 200)"
    return 0
  fi

  # sinal
  t0=$SECONDS
  if [ "${SIG_TYPE[0]}" = "none" ] || [ "$DRY_RUN" = "1" ]; then
    sig_ok=1
  elif poll "$SIGNAL_TIMEOUT" "$SIGNAL_INTERVAL" signal_seen; then
    sig_ok=1
  fi
  t_signal=$((SECONDS - t0))

  # correcao (sempre, mesmo sem sinal, para nao deixar a falha viva)
  curl -s --max-time 60 -o /dev/null -X DELETE "$OPS_URL/api/faults/$active_id" || true
  t0=$SECONDS
  wait_recovery "$active_id"
  t_recover=$((SECONDS - t0))

  local timings="injecao ${t_inject}s, sinal ${t_signal}s, recuperacao ${t_recover}s"
  if [ "$sig_ok" != 1 ]; then
    fail "$id" "sinal nao apareceu em ${SIGNAL_TIMEOUT}s [${SIG_TYPE[*]}: ${SIG_QUERY[*]}; ultimo: ${SIG_LAST:-nenhum}] ($timings; recuperacao: $RECOVERY_RESULT)"
  elif [ "$RECOVERY_RESULT" != "recovered" ]; then
    fail "$id" "recuperacao: $RECOVERY_RESULT; verificacoes que falharam: $(failing_checks "$active_id") ($timings)"
  else
    ok "$id ($timings)"
  fi
  [ "$SETTLE" -gt 0 ] && sleep "$SETTLE"
  return 0
}

main() {
  case "$MODE" in full|lite) ;; *) echo "Uso: $0 [full|lite]" >&2; exit 2 ;; esac
  [ "$DRY_RUN" = "1" ] && setup_dry_run
  check_deps
  [ -r "$SIGNALS_FILE" ] || { echo "arquivo de sinais ausente: $SIGNALS_FILE" >&2; exit 2; }

  local catalog
  catalog=$(ops_catalog) || catalog=""
  if ! jq -e 'type == "array" and length > 0' <<<"$catalog" >/dev/null 2>&1; then
    fail "catalogo" "GET $OPS_URL/api/faults/catalog nao retornou uma lista (ops-control no ar?)"
    echo "Resumo ($MODE): $PASS OK, $FAILS FAIL, $SKIPS SKIP"
    exit 1
  fi

  WORK_DIR=$(mktemp -d)
  SSE_FILE="$WORK_DIR/events.sse"
  : > "$SSE_FILE"
  trap cleanup EXIT
  trap 'on_signal 130' INT
  trap 'on_signal 143' TERM
  sse_start
  start_traffic
  [ "$DRY_RUN" = "1" ] || sleep 10 # deixa o trafego de fundo aparecer no Prometheus antes da primeira linha de base

  local row id min avail reason
  while IFS=$'\t' read -r id min avail reason; do
    if [ -n "$ONLY" ] && ! grep -qE "(^|,)$id(,|\$)" <<<"$ONLY"; then continue; fi
    if [ "$avail" != "true" ]; then
      skip "$id" "$reason"
    elif [ "$MODE" = "lite" ] && [ "$min" = "full" ]; then
      skip "$id" "requer perfil completo"
    else
      run_fault "$id"
    fi
  done < <(jq -r '.[] | [.id, .minProfile, (.available|tostring), (.unavailableReason // "indisponivel")] | @tsv' <<<"$catalog")

  # nunca deixar falha viva
  curl -s --max-time 30 -o /dev/null -X DELETE "$OPS_URL/api/faults" || true
  FAULT_INJECTED=0

  echo "Resumo ($MODE): $PASS OK, $FAILS FAIL, $SKIPS SKIP"
  if [ "$DRY_RUN" = "1" ]; then echo "(DRY_RUN: nada foi executado de verdade)"; exit 0; fi
  [ "$FAILS" -eq 0 ]
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main
fi
