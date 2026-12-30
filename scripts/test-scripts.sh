#!/usr/bin/env bash
# Testes sem docker dos scripts smoke-e2e.sh e measure-memory.sh:
#  - parsing de unidades do docker stats e limites;  - helper poll (sucesso e timeout);
#  - smoke completo contra servidores HTTP simulados (python3) + stub de `docker`;
#  - dry-run.   Uso: scripts/test-scripts.sh
set -uo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FAILED=0
t() { # t nome esperado obtido
  if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: esperado '$2', obtido '$3'"; FAILED=$((FAILED + 1)); fi
}

# --- measure-memory: unidades e limites ---
# shellcheck source=measure-memory.sh
source "$DIR/measure-memory.sh"; set +e
t "to_mib MiB" 123.40 "$(to_mib 123.4MiB)"
t "to_mib GiB" 1228.80 "$(to_mib 1.2GiB)"
t "to_mib KiB" 0.50 "$(to_mib 512KiB)"
t "to_mib B" 0.00 "$(to_mib 100B)"
t "to_mib MB (decimal)" 95.37 "$(to_mib 100MB)"
t "to_mib kB (decimal)" 0.86 "$(to_mib 900kB)"
t "to_mib invalida" ERR "$(to_mib abc 2>/dev/null)"
t "limite full" 5734.4 "$(limit_mib full)"
t "limite lite" 3584.0 "$(limit_mib lite)"
sorted=$(printf 'a 10MiB / 1GiB\nb 1.5GiB / 2GiB\nc 300MiB / 400MiB\n' | parse_stats | awk '{print $2}' | tr '\n' ' ')
t "ordenacao desc" "b c a " "$sorted"
printf 'a 3000MiB\nb 1000MiB\n' | parse_stats | report_table 3584.0 >/dev/null 2>&1; t "estouro -> rc 1" 1 $?
printf 'a 1000MiB\nb 1000MiB\n' | parse_stats | report_table 3584.0 >/dev/null 2>&1; t "dentro -> rc 0" 0 $?

# --- poll ---
# shellcheck source=smoke-e2e.sh
source "$DIR/smoke-e2e.sh"; set +e
poll 5 1 true; t "poll sucesso imediato" 0 $?
start=$SECONDS; poll 2 1 false; rc=$?; el=$((SECONDS - start))
t "poll timeout rc" 1 $rc
t "poll timeout dura ~2s" 1 "$([ "$el" -ge 2 ] && [ "$el" -le 4 ] && echo 1 || echo 0)"
c=0; f() { c=$((c + 1)); [ "$c" -ge 3 ]; }; poll 10 0 f; t "poll sucesso apos 3 tentativas" "0:3" "$?:$c"
poll 0 1 false; t "poll timeout 0 tenta uma vez" 1 $?

# --- smoke contra mocks ---
command -v python3 >/dev/null && command -v jq >/dev/null || { echo "SKIP smoke mock (python3/jq ausentes)"; exit "$FAILED"; }
STUB="$(mktemp -d)"; trap 'kill $(jobs -p) 2>/dev/null; rm -rf "$STUB"' EXIT
cat > "$STUB/docker" <<'DK'
#!/usr/bin/env bash
# stub: `compose version`; producer le stdin; consumer imprime o marcador gravado pelo producer
case "$*" in
  *"compose version"*) exit 0 ;;
  *console-producer*) cat > "$STUB_DIR/marker"; exit 0 ;;
  *console-consumer*) cat "$STUB_DIR/marker" 2>/dev/null; exit 0 ;;
esac
exit 0
DK
chmod +x "$STUB/docker"
cat > "$STUB/mock.py" <<'PY'
import json, sys, re, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs
state = {"tid": None, "rid": None, "uid": None, "n": 0}
SERVICES = sys.argv[2].split(",")
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def send(self, code, body, headers=None):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        for k, v in (headers or {}).items(): self.send_header(k, v)
        self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)
    def do_POST(self):
        ln = int(self.headers.get("Content-Length", 0)); self.rfile.read(ln)
        rid = self.headers.get("X-Request-Id")
        hdr = {"X-Request-Id": rid, "Content-Type": "application/json"}
        if self.path.endswith("/accounts"):
            self.send(201, {"id": "acc-%d" % state["n"], "ownerUserId": "x", "balance": 1}, hdr); state["n"] += 1
        else:
            state["rid"] = rid; state["uid"] = self.headers.get("X-User-Id")
            state["tid"] = self.headers.get("traceparent").split("-")[1]
            state["n"] += 100
            self.send(201, {"transferId": "t", "status": "COMPLETED"}, hdr)
    def do_GET(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        if u.path == "/actuator/health": return self.send(200, {"status": "UP"})
        if u.path == "/v3/api-docs": return self.send(200, {"openapi": "3"})
        if u.path.startswith("/api/traces/"):
            if u.path.split("/")[-1] != state["tid"]: return self.send(404, b"trace not found")
            batches = [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": s}}]},
                        "scopeSpans": [{"spans": [{"attributes": [{"key": "server.port", "value": {"intValue": "18086"}}]}]}]}
                       for s in SERVICES]
            return self.send(200, {"batches": batches})
        if u.path == "/loki/api/v1/query_range":
            query = q["query"][0]
            ok = state["rid"] and state["rid"] in query and state["uid"] in query and state["tid"] in query
            vals = [["1", "msg"]] if ok and "| json" not in query and "| trace_id=" in query else []
            return self.send(200, {"data": {"result": [{"values": vals}] if vals else []}})
        if u.path == "/api/v1/query":
            return self.send(200, {"data": {"result": [{"value": [0, str(state["n"] // 100)]}]}})
        self.send(404, {})
for p in sys.argv[1].split(","):
    t = ThreadingHTTPServer(("127.0.0.1", int(p)), H); threading.Thread(target=t.serve_forever, daemon=True).start()
threading.Event().wait()
PY
run_smoke() { # modo servicos -> imprime saida; define SMOKE_RC
  python3 "$STUB/mock.py" 8080,8081,8082,8083,8084,8085 "$2" & local pid=$!
  sleep 1
  rm -f "$STUB/marker"
  out=$(PATH="$STUB:$PATH" STUB_DIR="$STUB" POLL_TIMEOUT=3 POLL_INTERVAL=1 READY_TIMEOUT=5 \
        LOKI_URL=http://localhost:8080 TEMPO_URL=http://localhost:8080 PROM_URL=http://localhost:8080 "$DIR/smoke-e2e.sh" "$1" 2>&1)
  SMOKE_RC=$?
  kill $pid 2>/dev/null; wait $pid 2>/dev/null
}
if ss -ltn 2>/dev/null | grep -qE ':808[0-5] '; then
  echo "SKIP smoke mock (portas 8080-8085 ocupadas)"
else
  run_smoke full api-gateway,transfer-service,account-service,fraud-service,notification-service,statement-service
  t "smoke full (mock) rc" 0 "$SMOKE_RC"
  t "smoke full (mock) sem FAIL" 0 "$(grep -c '^FAIL' <<<"$out")"
  t "smoke full (mock) 6 swaggers OK" 6 "$(grep -c '^OK   swagger' <<<"$out")"
  t "smoke full (mock) DLQ OK" 1 "$(grep -c '^OK   mensagem malformada' <<<"$out")"
  run_smoke lite api-gateway,transfer-service,account-service
  t "smoke lite (mock) rc" 0 "$SMOKE_RC"
  t "smoke lite (mock) SKIPs" 5 "$(grep -c '^SKIP' <<<"$out")"
  run_smoke full api-gateway,transfer-service,account-service
  t "smoke detecta servicos ausentes (rc 1)" 1 "$SMOKE_RC"
  t "smoke reporta fraud ausente" 1 "$(grep -c 'FAIL trace completo.*fraud-service' <<<"$out")"
fi

# --- chaos-e2e contra mocks (ops-control + Prometheus + gateway num so servidor) ---
CHAOS_PORT=18090
cat > "$STUB/chaos-mock.py" <<'PY'
import json, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse
CATALOG = [
    {"id": "http-500", "minProfile": "lite", "available": True, "unavailableReason": None},
    {"id": "kafka-down", "minProfile": "full", "available": True, "unavailableReason": None},
    {"id": "packet-loss", "minProfile": "full", "available": False, "unavailableReason": "sem netem"},
]
state = {"n": 0, "recovered": [], "seq": 0, "queries": 0}
lock = threading.Lock()
class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"
    def log_message(self, *a): pass
    def send(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)
    def do_POST(self):
        ln = int(self.headers.get("Content-Length", 0)); body = self.rfile.read(ln)
        if self.path == "/api/faults":
            fid = json.loads(body)["faultId"]
            with lock: state["seq"] += 1; i = "act-%s-%d" % (fid, state["seq"])
            return self.send(201, {"id": i, "faultId": fid, "state": "ACTIVE"})
        if self.path == "/api/accounts": return self.send(201, {"id": "acc-1"})
        self.send(200, {})
    def do_DELETE(self):
        if self.path == "/api/faults" and len(sys.argv) > 2:
            with open(sys.argv[2], "a") as f: f.write("revert-all\n")
        if self.path.startswith("/api/faults/"):
            with lock: state["recovered"].append(self.path.rsplit("/", 1)[1])
        self.send(202, {})
    def do_GET(self):
        u = urlparse(self.path)
        if u.path == "/api/faults/catalog": return self.send(200, CATALOG)
        if u.path == "/api/v1/query":
            with lock: state["queries"] += 1; v = state["queries"]
            return self.send(200, {"data": {"result": [{"value": [0, str(v)]}]}})
        if u.path == "/api/events":
            self.send_response(200); self.send_header("Content-Type", "text/event-stream"); self.end_headers()
            self.wfile.write(b":conectado\n\n"); self.wfile.flush(); sent = 0
            while True:
                with lock: pending = state["recovered"][sent:]
                for i in pending:
                    ev = "fault.recovery_timeout" if "-bad" in i else "fault.recovered"
                    self.wfile.write(("event:%s\ndata:{\"id\":\"%s\",\"state\":\"X\"}\n\n" % (ev, i)).encode()); sent += 1
                self.wfile.flush(); time.sleep(0.2)
        self.send(200, {})
class S(ThreadingHTTPServer): daemon_threads = True
S(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
PY
cat > "$STUB/signals.json" <<'JS'
{"http-500":   {"profile":"lite","type":"prom-counter","query":"x","threshold":0},
 "kafka-down": {"profile":"full","type":"prom-gauge","query":"x","op":">","threshold":0},
 "packet-loss":{"profile":"full","type":"prom-gauge","query":"x","op":">","threshold":0}}
JS
run_chaos() { # modo [env...] -> imprime saida; define CHAOS_RC
  local mode="$1"; shift
  python3 "$STUB/chaos-mock.py" "$CHAOS_PORT" & local pid=$!
  sleep 1
  out=$(env OPS_URL=http://127.0.0.1:$CHAOS_PORT PROM_URL=http://127.0.0.1:$CHAOS_PORT GATEWAY_URL=http://127.0.0.1:$CHAOS_PORT \
        LOKI_URL=http://127.0.0.1:$CHAOS_PORT SIGNALS_FILE="$STUB/signals.json" SIGNAL_TIMEOUT=6 SIGNAL_INTERVAL=1 \
        RECOVERY_TIMEOUT=6 SETTLE=0 TRAFFIC_RPS=5 "$@" "$DIR/chaos-e2e.sh" "$mode" 2>&1)
  CHAOS_RC=$?
  kill $pid 2>/dev/null; wait $pid 2>/dev/null
}
if ss -ltn 2>/dev/null | grep -qE ":$CHAOS_PORT "; then
  echo "SKIP chaos-e2e mock (porta $CHAOS_PORT ocupada)"
else
  run_chaos full
  t "chaos full (mock) rc" 0 "$CHAOS_RC"
  t "chaos full (mock) 2 OK" 2 "$(grep -c '^OK   ' <<<"$out")"
  t "chaos full (mock) SKIP indisponivel com motivo" 1 "$(grep -c '^SKIP packet-loss: sem netem' <<<"$out")"
  run_chaos lite
  t "chaos lite (mock) rc" 0 "$CHAOS_RC"
  t "chaos lite (mock) 1 OK" 1 "$(grep -c '^OK   ' <<<"$out")"
  t "chaos lite (mock) SKIP da falha full" 1 "$(grep -c '^SKIP kafka-down: requer perfil completo' <<<"$out")"
  run_chaos full ONLY=http-500 'SIGNALS_FILE='"$STUB"'/nosignal.json'
  t "chaos sem arquivo de sinais rc 2" 2 "$CHAOS_RC"
  sed 's/"threshold":0}/"threshold":999999}/' "$STUB/signals.json" > "$STUB/signals-hard.json"
  run_chaos full ONLY=http-500,kafka-down SIGNALS_FILE="$STUB/signals-hard.json" SIGNAL_TIMEOUT=2
  t "chaos sinal que nao aparece -> rc 1" 1 "$CHAOS_RC"
  t "chaos sinal que nao aparece -> FAIL por falha" 2 "$(grep -c '^FAIL ' <<<"$out")"
  t "chaos so roda as falhas de ONLY" 0 "$(grep -c 'packet-loss' <<<"$out")"
fi

# interrupcao: SIGTERM no meio de uma falha deve reverter tudo (DELETE /api/faults) e sair com rc != 0
if ! ss -ltn 2>/dev/null | grep -qE ":$CHAOS_PORT "; then
  REVERT_LOG="$STUB/revert.log"; : > "$REVERT_LOG"
  python3 "$STUB/chaos-mock.py" "$CHAOS_PORT" "$REVERT_LOG" & mpid=$!
  sleep 1
  env OPS_URL=http://127.0.0.1:$CHAOS_PORT PROM_URL=http://127.0.0.1:$CHAOS_PORT GATEWAY_URL=http://127.0.0.1:$CHAOS_PORT \
      LOKI_URL=http://127.0.0.1:$CHAOS_PORT SIGNALS_FILE="$STUB/signals-hard.json" SIGNAL_TIMEOUT=60 SIGNAL_INTERVAL=1 \
      SETTLE=0 ONLY=http-500 "$DIR/chaos-e2e.sh" full >"$STUB/chaos-int.out" 2>&1 & cpid=$!
  sleep 14 # 10 s de aquecimento do trafego + injecao + 1o poll do sinal
  kill -TERM "$cpid" 2>/dev/null; wait "$cpid"; INT_RC=$?
  kill $mpid 2>/dev/null; wait $mpid 2>/dev/null
  t "chaos interrompido (SIGTERM) -> rc 143" 143 "$INT_RC"
  t "chaos interrompido reverte falhas (DELETE /api/faults, 1 vez)" 1 "$(grep -c revert-all "$REVERT_LOG")"
fi

# --- dry-run ---
out=$(DRY_RUN=1 "$DIR/smoke-e2e.sh" full 2>&1); t "dry-run smoke rc 0" 0 $?
t "dry-run smoke imprime comandos" 1 "$(grep -q 'DRY curl' <<<"$out" && echo 1 || echo 0)"
out=$(DRY_RUN=1 "$DIR/chaos-e2e.sh" full 2>&1); t "dry-run chaos full rc 0" 0 $?
t "dry-run chaos imprime comandos" 1 "$(grep -q 'DRY curl.*api/faults' <<<"$out" && echo 1 || echo 0)"
t "dry-run chaos full: 22 OK" 22 "$(grep -c '^OK   ' <<<"$out")"
t "dry-run chaos cobre as 22 falhas do catalogo" 22 "$(jq 'keys | length' "$DIR/chaos-signals.json")"
LITE_FULL_ONLY=$(jq '[.[] | select(.profile == "full")] | length' "$DIR/chaos-signals.json")
out=$(DRY_RUN=1 "$DIR/chaos-e2e.sh" lite 2>&1); t "dry-run chaos lite rc 0" 0 $?
t "dry-run chaos lite: SKIP das falhas full" "$LITE_FULL_ONLY" "$(grep -c '^SKIP .*requer perfil completo' <<<"$out")"
t "dry-run chaos lite: OK das falhas lite" "$((22 - LITE_FULL_ONLY))" "$(grep -c '^OK   ' <<<"$out")"
t "todos os scripts .sh sao executaveis" "" "$(find "$DIR" -name '*.sh' ! -perm -u+x)"
out=$(DRY_RUN=1 "$DIR/measure-memory.sh" lite 2>&1); t "dry-run memoria rc 0" 0 $?

echo; [ "$FAILED" -eq 0 ] && echo "Todos os testes passaram" || echo "$FAILED teste(s) falharam"
exit "$FAILED"
