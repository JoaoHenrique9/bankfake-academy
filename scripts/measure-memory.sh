#!/usr/bin/env bash
# Mede o uso de memoria da stack BankFake. Uso: scripts/measure-memory.sh [full|lite]   (padrao: full)
#
# 1) espera o gateway ficar pronto; 2) gera carga leve (uma transferencia pequena por ~1 s, em
# segundo plano) durante LOAD_SECONDS (padrao 120); 3) coleta `docker stats --no-stream`
# dos containers do projeto (nomes bankfake-*); 4) imprime tabela ordenada por uso + total;
# 5) sai com 1 se o total passar do orcamento.
#
# Orcamento: 5,3 GB (full) e 3,2 GB (lite). Os "GB" do orcamento sao tratados como GiB:
# limite = GB * 1024 MiB (full = 5427,2 MiB; lite = 3276,8 MiB), a mesma base binaria do docker stats.
#
# Os mem_limit somam 5266 MiB (full) e 3040 MiB (lite), incluindo ops-control (320m) e ops-center (16m).
#
# Variaveis: LOAD_SECONDS, GATEWAY_URL, PROJECT_PREFIX (padrao "bankfake-"), DRY_RUN=1,
#            STATS_INPUT=<arquivo> (usa linhas "nome uso" do arquivo em vez do docker stats).
set -euo pipefail

MODE="${1:-full}"
GATEWAY_URL="${GATEWAY_URL:-http://localhost:8080}"
LOAD_SECONDS="${LOAD_SECONDS:-120}"
PROJECT_PREFIX="${PROJECT_PREFIX:-bankfake-}"
DRY_RUN="${DRY_RUN:-0}"
STATS_INPUT="${STATS_INPUT:-}"
LOAD_PID=""

# to_mib "123.4MiB" -> MiB (decimal). Aceita B, kB/KB, KiB, MB, MiB, GB, GiB, TB, TiB.
# Unidades SI (kB, MB, GB) sao convertidas pela base decimal; Ki/Mi/Gi pela binaria.
to_mib() {
  awk -v s="$1" 'BEGIN {
    if (match(s, /^[0-9]*\.?[0-9]+/) == 0) { print "ERR"; exit 1 }
    n = substr(s, 1, RLENGTH) + 0
    u = substr(s, RLENGTH + 1)
    if      (u == "B")                    f = 1 / 1048576
    else if (u == "kB" || u == "KB")      f = 1000 / 1048576
    else if (u == "KiB")                  f = 1 / 1024
    else if (u == "MB")                   f = 1000000 / 1048576
    else if (u == "MiB")                  f = 1
    else if (u == "GB")                   f = 1000000000 / 1048576
    else if (u == "GiB")                  f = 1024
    else if (u == "TB")                   f = 1000000000000 / 1048576
    else if (u == "TiB")                  f = 1048576
    else { print "ERR"; exit 1 }
    printf "%.2f\n", n * f
  }'
}

# limit_mib full|lite -> limite em MiB (GB do orcamento tratado como GiB)
limit_mib() {
  case "$1" in
    full) awk 'BEGIN { printf "%.1f\n", 5.3 * 1024 }' ;;
    lite) awk 'BEGIN { printf "%.1f\n", 3.2 * 1024 }' ;;
    *) return 1 ;;
  esac
}

# parse_stats: stdin "<nome> <uso> / <limite>" (ou so "<nome> <uso>") -> "<MiB> <nome>" ordenado desc.
parse_stats() {
  local name usage rest mib
  while read -r name usage rest; do
    [ -n "${name:-}" ] || continue
    mib=$(to_mib "$usage") || { echo "uso invalido para $name: '$usage'" >&2; return 1; }
    echo "$mib $name"
  done | sort -rn
}

# report_table <limite_mib>: stdin = saida de parse_stats; imprime tabela + total; retorna 1 se exceder.
report_table() {
  local limit="$1"
  awk -v limit="$limit" '
    { mib[NR] = $1; name[NR] = $2; total += $1 }
    END {
      printf "%-34s %12s\n", "CONTAINER", "MEM (MiB)"
      for (i = 1; i <= NR; i++) printf "%-34s %12.1f\n", name[i], mib[i]
      printf "%-34s %12.1f\n", "TOTAL", total
      printf "%-34s %12.1f\n", "LIMITE", limit
      if (total > limit) { printf "FAIL: total %.1f MiB excede o limite de %.1f MiB\n", total, limit; exit 1 }
      printf "OK: total %.1f MiB dentro do limite de %.1f MiB\n", total, limit
    }'
}

stop_load() {
  if [ -n "$LOAD_PID" ] && kill -0 "$LOAD_PID" 2>/dev/null; then
    kill "$LOAD_PID" 2>/dev/null || true
    wait "$LOAD_PID" 2>/dev/null || true
  fi
  LOAD_PID=""
}

post() { # $1 path, $2 body
  curl -s --max-time 10 -X POST "$GATEWAY_URL$1" -H 'Content-Type: application/json' \
    -H 'X-User-Id: mem-load' -d "$2"
}

load_loop() {
  local a b end
  a=$(post /api/accounts '{"ownerUserId":"mem-load-a","initialBalance":100000.00}' | jq -r '.id // empty')
  b=$(post /api/accounts '{"ownerUserId":"mem-load-b","initialBalance":0.00}' | jq -r '.id // empty')
  if [ -z "$a" ] || [ -z "$b" ]; then
    echo "carga: falha ao criar contas" >&2
    return 1
  fi
  end=$(( SECONDS + LOAD_SECONDS ))
  while [ "$SECONDS" -lt "$end" ]; do
    post /api/transfers "{\"fromAccountId\":\"$a\",\"toAccountId\":\"$b\",\"amount\":0.01,\"interbank\":false}" >/dev/null || true
    sleep 1
  done
}

wait_gateway() {
  local i
  for ((i = 0; i < 40; i++)); do
    [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$GATEWAY_URL/actuator/health" 2>/dev/null || true)" = "200" ] && return 0
    sleep 3
  done
  return 1
}

collect_stats() {
  if [ -n "$STATS_INPUT" ]; then
    cat "$STATS_INPUT"
  else
    docker stats --no-stream --format '{{.Name}} {{.MemUsage}}' | awk -v p="$PROJECT_PREFIX" 'index($1, p) == 1 && $1 !~ /-runner-run-/'
    # (o container runner dos testes, bankfake-runner-run-*, fica fora da soma)
  fi
}

main() {
  case "$MODE" in full|lite) ;; *) echo "Uso: $0 [full|lite]" >&2; exit 2 ;; esac
  local limit
  limit=$(limit_mib "$MODE")

  if [ "$DRY_RUN" = "1" ]; then
    echo "DRY: esperar $GATEWAY_URL/actuator/health (ate 120 s)"
    echo "DRY: carga em segundo plano por ${LOAD_SECONDS}s: POST $GATEWAY_URL/api/accounts (x2) e POST $GATEWAY_URL/api/transfers a cada 1 s"
    echo "DRY: docker stats --no-stream --format '{{.Name}} {{.MemUsage}}' (filtro: nomes ${PROJECT_PREFIX}*)"
    echo "DRY: limite ($MODE) = $limit MiB"
    return 0
  fi

  if [ -z "$STATS_INPUT" ]; then
    for bin in curl jq docker; do
      command -v "$bin" >/dev/null 2>&1 || { echo "Dependencia ausente: $bin" >&2; exit 2; }
    done
    trap stop_load EXIT INT TERM
    echo "Aguardando o gateway..."
    wait_gateway || { echo "FAIL: gateway nao ficou pronto" >&2; exit 1; }
    echo "Gerando carga leve por ${LOAD_SECONDS}s..."
    load_loop &
    LOAD_PID=$!
    sleep "$LOAD_SECONDS"
  fi

  local table
  table=$(collect_stats | parse_stats)
  [ -n "$table" ] || { echo "FAIL: nenhum container ${PROJECT_PREFIX}* encontrado no docker stats" >&2; exit 1; }
  report_table "$limit" <<<"$table"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main
fi
