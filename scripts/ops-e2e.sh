#!/usr/bin/env bash
# E2E da Fase 3 (operacao): portal, Mission Control e Load Generator, com a stack no ar.
# Uso: scripts/ops-e2e.sh [full|lite]   (padrao: full)
#
#   1. portal: os servicos disponiveis no perfil respondem /v3/api-docs;
#   2. visao geral: todos os componentes do perfil sobem saudaveis;
#   3. carga: LOAD_SECONDS s a LOAD_RPS req/s atingem >= 90% do alvo, com 404 e 422 de negocio e sem 5xx,
#      e o trafego aparece no Prometheus;
#   4. base: a latencia de base chega ao cliente, e parar a carga remove as regras do servico;
#   5. falha: redis-down leva o Redis a DOWN na visao geral, e a correcao o traz de volta.
#
# Cada verificacao imprime OK ou FAIL; o codigo de saida e 1 se houver algum FAIL.
# Variaveis: OPS_URL, PROM_URL, ACCOUNT_URL, SWAGGER_HOST=service (usa os nomes da rede do Compose, no runner),
#   CHAOS_TOKEN (padrao: o do .env), LOAD_SECONDS (30), LOAD_RPS (30).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODE="${1:-full}"
OPS_URL="${OPS_URL:-http://localhost:8090}"
PROM_URL="${PROM_URL:-http://localhost:9090}"
SWAGGER_HOST="${SWAGGER_HOST:-localhost}"
if [ "$SWAGGER_HOST" = "service" ]; then ACCOUNT_URL="${ACCOUNT_URL:-http://account-service:8081}"; fi
ACCOUNT_URL="${ACCOUNT_URL:-http://localhost:8081}"
CHAOS_TOKEN="${CHAOS_TOKEN:-$(sed -n 's/^CHAOS_TOKEN=//p' "$SCRIPT_DIR/../.env" 2>/dev/null || true)}"
LOAD_SECONDS="${LOAD_SECONDS:-30}"
LOAD_RPS="${LOAD_RPS:-30}"

PASS=0
FAILS=0
REDIS_FAULT=0
ok()   { PASS=$((PASS + 1)); echo "OK   $1"; }
fail() { FAILS=$((FAILS + 1)); echo "FAIL $1: $2"; }
check() { # check NOME DETALHE cmd...: OK se cmd sair com 0
  local name="$1" detail="$2"
  shift 2
  if "$@"; then ok "$name"; else fail "$name" "$detail"; fi
}

get() { curl -s --max-time 15 "$@" || true; }
poll() { # poll TIMEOUT cmd...: repete a cada 2 s ate sair com 0
  local deadline=$((SECONDS + $1))
  shift
  until "$@"; do
    (( SECONDS < deadline )) || return 1
    sleep 2
  done
}

http_ok() { [ "$(get -o /dev/null -w '%{http_code}' "$1")" = "200" ]; }

cleanup() { # nunca deixa carga nem falha viva, nem se o script for interrompido
  get -o /dev/null -X DELETE "$OPS_URL/api/load"
  if [ "$REDIS_FAULT" = 1 ]; then get -o /dev/null -X DELETE "$OPS_URL/api/faults"; fi
}

# --- consultas -----------------------------------------------------------------------------------

jq_true() { jq -e "$2" <<<"$1" >/dev/null 2>&1; } # jq_true JSON FILTRO
component_status() { get "$OPS_URL/api/overview" | jq -r --arg id "$1" '.components[]? | select(.id == $id) | .status'; }
component_is() { [ "$(component_status "$1")" = "$2" ]; }
not_up() { get "$OPS_URL/api/overview" | jq -r '[.components[]? | select(.status != "UP" and .status != "BLOCKED") | "\(.id)=\(.status) (\(.reasons | join(", ")))"] | join("; ")'; }
all_up() { jq_true "$(get "$OPS_URL/api/overview")" '.dockerAvailable and .prometheusAvailable and ([.components[] | select(.status != "UP" and .status != "BLOCKED")] | length == 0)'; }
has_stats() { jq_true "$(get "$OPS_URL/api/overview")" '[.components[] | select(.status != "BLOCKED" and .memoryMb == null)] | length == 0'; }
load_state() { get "$OPS_URL/api/load" | jq -r '.state // empty'; }
load_over() { case "$(load_state)" in FINISHED|STOPPED) return 0 ;; *) return 1 ;; esac; }
base_rules() { get -H "X-Chaos-Token: $CHAOS_TOKEN" "$ACCOUNT_URL/chaos/state" | jq -r '[.rules[]? | select(.id | startswith("zz-load"))] | length'; }
base_rules_are() { [ "$(base_rules)" = "$1" ]; }
business_rps() {
  get -G "$PROM_URL/api/v1/query" --data-urlencode \
    'query=sum(rate(http_server_requests_seconds_count{service="api-gateway",uri!~"/actuator.*"}[1m]))' \
    | jq -r '.data.result[0].value[1] // "0"'
}
rps_visible() { awk -v v="$(business_rps)" -v min="$((LOAD_RPS / 4))" 'BEGIN { exit !(v + 0 > min) }'; }

start_load() { # $1 = segundos, $2 = latencia de base; imprime o codigo HTTP
  local full=0
  if [ "$MODE" = "full" ]; then full=10; fi
  curl -s -o /dev/null --max-time 60 -w '%{http_code}' -X POST "$OPS_URL/api/load" -H 'Content-Type: application/json' -d "$(
    jq -nc --argjson rps "$LOAD_RPS" --argjson s "$1" --argjson base "$2" --argjson full "$full" '{
      pattern: "CONSTANT", rps: $rps, users: 40, durationSeconds: $s, baseLatencyMs: $base, businessErrorPercent: 10,
      mix: {balance: 60, transfer: 30, interbank: $full, statement: $full, notification: $full}}')" || true
}

# --- verificacoes --------------------------------------------------------------------------------

check_portal() {
  local portal id url expected=6
  if [ "$MODE" = "lite" ]; then expected=3; fi
  portal=$(get "$OPS_URL/api/portal")
  check "portal lista $expected servicos disponiveis" "resposta: $(head -c 200 <<<"$portal")" \
    jq_true "$portal" "(.services | length == 6) and ([.services[] | select(.available)] | length == $expected)"
  while IFS=$'\t' read -r id url; do
    if [ "$SWAGGER_HOST" = "service" ]; then url="${url/localhost/$id}"; fi
    check "swagger $id" "sem HTTP 200 em $url por 60 s" poll 60 http_ok "$url" # o gateway e o ultimo a subir
  done < <(jq -r '.services[]? | select(.available) | [.id, .openApiUrl] | @tsv' <<<"$portal")
}

check_load() {
  local code load
  code=$(start_load "$LOAD_SECONDS" 0)
  check "carga inicia" "HTTP $code" [ "$code" = "201" ]
  check "segunda carga e recusada" "esperado 409" [ "$(start_load 10 0)" = "409" ]
  check "trafego aparece no Prometheus" "rps no gateway: $(business_rps)" poll $((LOAD_SECONDS + 20)) rps_visible
  poll $((LOAD_SECONDS + 20)) load_over || true
  load=$(get "$OPS_URL/api/load")
  check "carga termina" "estado $(jq -r .state <<<"$load")" jq_true "$load" '.state == "FINISHED"'
  local totals
  totals=$(jq -c .totals <<<"$load")
  check "carga atinge 90% do alvo" "$totals" jq_true "$load" ".totals.sent >= $((LOAD_RPS * LOAD_SECONDS * 9 / 10))"
  check "carga traz 200, 201, 404 e 422" "$totals" jq_true "$load" '.totals.byStatus | has("200") and has("201") and has("404") and has("422")'
  check "carga sem 5xx nem erro de rede" "$totals" jq_true "$load" '[.totals.byStatus | keys[] | select(test("^[1-4]") | not)] | length == 0'
}

check_base_rules() {
  local code
  code=$(start_load 60 300)
  check "carga com latencia de base inicia" "HTTP $code" [ "$code" = "201" ]
  check "regra de base instalada no account-service" "regras: $(base_rules)" base_rules_are 1
  sleep 6
  local load
  load=$(get "$OPS_URL/api/load")
  check "latencia de base chega ao cliente" "$(jq -c .totals <<<"$load")" jq_true "$load" '.totals.p50Ms >= 240'
  get -o /dev/null -X DELETE "$OPS_URL/api/load"
  check "parar encerra a carga" "estado $(load_state)" poll 15 load_over
  check "parar remove as regras de base" "regras: $(base_rules)" base_rules_are 0
}

check_fault() {
  local code
  REDIS_FAULT=1
  code=$(get -o /dev/null -w '%{http_code}' -X POST "$OPS_URL/api/faults" -H 'Content-Type: application/json' -d '{"faultId":"redis-down"}')
  check "injeta redis-down" "HTTP $code" [ "$code" = "201" ]
  check "Redis aparece fora do ar" "estado $(component_status redis)" poll 30 component_is redis DOWN
  check "falha aparece na visao geral" "sem incidente" \
    jq_true "$(get "$OPS_URL/api/overview")" '[.incidents[].faultId] | index("redis-down") != null'
  get -o /dev/null -X DELETE "$OPS_URL/api/faults"
  check "Redis volta depois da correcao" "estado $(component_status redis)" poll 60 component_is redis UP
}

main() {
  case "$MODE" in full|lite) ;; *) echo "Uso: $0 [full|lite]" >&2; exit 2 ;; esac
  local bin
  for bin in curl jq awk; do
    command -v "$bin" >/dev/null 2>&1 || { echo "Dependencia ausente: $bin" >&2; exit 2; }
  done
  trap cleanup EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM

  check_portal
  check "componentes saudaveis" "$(not_up)" poll 60 all_up
  check "CPU e memoria por container" "sem dado de algum container" poll 40 has_stats
  check_load
  check_base_rules
  check_fault

  echo "Resumo ($MODE): $PASS OK, $FAILS FAIL"
  [ "$FAILS" -eq 0 ]
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main
fi
