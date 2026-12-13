#!/usr/bin/env bash
# Executa as consultas PromQL dos dashboards Grafana contra o Prometheus.
# OK = >=1 serie; EMPTY = consulta valida sem dados (depende de trafego); ERROR = falha (exit 1).
# Modos: padrao = estrito (EMPTY ou ERROR => exit 1; pega metrica/label errado).
#        ALLOW_EMPTY=1 = EMPTY vira aviso (exit 0), util antes de existir trafego.
# Uso: [ALLOW_EMPTY=1] GRAFANA=http://localhost:3000 PROM=http://localhost:9090 scripts/verify-dashboards.sh
# Loki: consulta via $LOKI/loki/api/v1/query_range (logs e metricas), OK se >=1 stream/serie.
# Tempo: busca TraceQL via $TEMPO/api/search?q=...&limit=1 (HTTP != 200 => ERROR; 0 traces => EMPTY).
#        Targets queryType=serviceMap (nodeGraph) sao SKIP (dependem do datasource de metricas).
# Dashboard kafka (kafka-exporter) e DLQ so tem dados no perfil full: no lite esses paineis ficam EMPTY
# (use ALLOW_EMPTY=1 ou suba o perfil full).
# Variaveis: $service -> ".*" (Prometheus/Tempo) e ".+" (Loki); $__auto/$__interval/$__range -> 5m no Loki.
set -euo pipefail

GRAFANA="${GRAFANA:-http://localhost:3000}"
PROM="${PROM:-http://localhost:9090}"
LOKI="${LOKI:-http://localhost:3100}"
TEMPO="${TEMPO:-http://localhost:3200}"
ALLOW_EMPTY="${ALLOW_EMPTY:-0}"

command -v curl >/dev/null || { echo "curl nao encontrado" >&2; exit 2; }
command -v jq >/dev/null || { echo "jq nao encontrado" >&2; exit 2; }

ok=0; empty=0; err=0; skipped=0

uids=$(curl -fsS "$GRAFANA/api/search?type=dash-db" | jq -r '.[].uid')
[ -n "$uids" ] || { echo "Nenhum dashboard encontrado em $GRAFANA" >&2; exit 1; }

substitute() {
  # $service entra em matchers =~"..." (regex): ".*" casa tudo.
  local e="$1"
  local iv=1m svc='.*'
  # Loki rejeita seletor so com matchers que casam vazio ({service_name=~".*"}): usa ".+" (= allValue do logs.json).
  [ "${2:-}" = "loki" ] && { iv=5m; svc='.+'; }
  e="${e//\$__rate_interval/$iv}"
  e="${e//\$__interval/$iv}"
  e="${e//\$__auto/$iv}"
  e="${e//\$__range/$iv}"
  e="${e//\$\{service\}/$svc}"
  e="${e//\$service/$svc}"
  printf '%s' "$e"
}

for uid in $uids; do
  dash=$(curl -fsS "$GRAFANA/api/dashboards/uid/$uid")
  title=$(jq -r '.dashboard.title' <<<"$dash")
  echo "== $title ($uid)"
  # Uma linha JSON por target: {panel, expr, ds}. Painel pode herdar o datasource do painel.
  if ! rows=$(jq -c '
    [.dashboard.panels[]? | select(.targets) | . as $p | .targets[] | select(.expr or .query or .queryType == "serviceMap")
      | {panel: $p.title, expr: (.expr // .query // ""), qt: (.queryType // ""),
         ds: (.datasource.type // $p.datasource.type // "prometheus")}] | .[]' <<<"$dash"); then
    echo "  ERROR nao foi possivel listar targets de $uid"; err=$((err+1)); continue
  fi
  while IFS= read -r row; do
    [ -n "$row" ] || continue
    panel=$(jq -r '.panel' <<<"$row")
    ds=$(jq -r '.ds' <<<"$row")
    expr=$(jq -r '.expr' <<<"$row")
    qt=$(jq -r '.qt' <<<"$row")
    if [ "$ds" = "tempo" ] && [ "$qt" = "serviceMap" ]; then
      echo "  SKIP  [$panel] service map/nodeGraph (nao verificavel via TraceQL)"
      skipped=$((skipped+1)); continue
    fi
    if [ "$ds" = "tempo" ]; then
      q=$(substitute "$expr")
      body=$(mktemp)
      code=$(curl -sS --max-time 20 -o "$body" -w '%{http_code}' -G --data-urlencode "q=$q" --data-urlencode "limit=1" "$TEMPO/api/search" || echo 000)
      if [ "$code" != "200" ]; then
        echo "  ERROR [$panel] Tempo HTTP $code: $(head -c 120 "$body")"; echo "        $q"; err=$((err+1))
      elif [ "$(jq -r '.traces | length' "$body" 2>/dev/null || echo 0)" -gt 0 ]; then
        echo "  OK    [$panel]"; ok=$((ok+1))
      else
        echo "  EMPTY [$panel] (nenhum trace; gere trafego)"; empty=$((empty+1))
      fi
      rm -f "$body"; continue
    fi
    if [ "$ds" = "loki" ]; then
      q=$(substitute "$expr" loki)
      now=$(date +%s)
      body=$(mktemp)
      if [ "$qt" = "instant" ]; then
        code=$(curl -sS --max-time 20 -o "$body" -w '%{http_code}' -G --data-urlencode "query=$q" \
          --data-urlencode "time=${now}000000000" "$LOKI/loki/api/v1/query" || echo 000)
      else
        code=$(curl -sS --max-time 20 -o "$body" -w '%{http_code}' -G --data-urlencode "query=$q" \
          --data-urlencode "start=$((now-900))000000000" --data-urlencode "end=${now}000000000" \
          --data-urlencode "limit=1" --data-urlencode "step=60" "$LOKI/loki/api/v1/query_range" || echo 000)
      fi
      if [ "$code" != "200" ]; then
        echo "  ERROR [$panel] Loki HTTP $code: $(head -c 160 "$body")"; echo "        $q"; err=$((err+1))
      elif [ "$(jq -r '.data.result | length' "$body" 2>/dev/null || echo 0)" -gt 0 ]; then
        echo "  OK    [$panel]"; ok=$((ok+1))
      else
        echo "  EMPTY [$panel] (sem logs; gere trafego)"; empty=$((empty+1))
      fi
      rm -f "$body"; continue
    fi
    if [ "$ds" != "prometheus" ]; then
      echo "  SKIP  [$panel] datasource=$ds (nao verificado)"
      skipped=$((skipped+1)); continue
    fi
    q=$(substitute "$expr")
    resp=$(curl -sS --max-time 20 --data-urlencode "query=$q" "$PROM/api/v1/query" || echo '{"status":"error","error":"curl falhou"}')
    if ! status=$(jq -r '.status // "error"' <<<"$resp" 2>/dev/null); then
      echo "  ERROR [$panel] resposta nao-JSON do Prometheus: ${resp:0:120}"
      echo "        $q"
      err=$((err+1)); continue
    fi
    if [ "$status" != "success" ]; then
      echo "  ERROR [$panel] $(jq -r '.error // "resposta invalida"' <<<"$resp")"
      echo "        $q"
      err=$((err+1))
    elif [ "$(jq -r '.data.result | length' <<<"$resp")" -gt 0 ]; then
      echo "  OK    [$panel]"; ok=$((ok+1))
    else
      echo "  EMPTY [$panel] (sem dados; gere trafego)"; empty=$((empty+1))
    fi
  done <<<"$rows"
done

echo
echo "Resumo: OK=$ok EMPTY=$empty ERROR=$err SKIP=$skipped (ALLOW_EMPTY=$ALLOW_EMPTY)"
if [ "$err" -gt 0 ]; then echo "FAIL (consultas com erro)"; exit 1; fi
if [ "$empty" -gt 0 ]; then
  if [ "$ALLOW_EMPTY" = "1" ]; then echo "PASS com avisos (EMPTY tolerado por ALLOW_EMPTY=1)"; exit 0; fi
  echo "FAIL (paineis sem dados; gere trafego ou use ALLOW_EMPTY=1)"; exit 1
fi
echo "PASS"
