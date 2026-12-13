#!/usr/bin/env bash
# Valida as regras de alerta do Prometheus (infra/prometheus/rules/*.yml).
# 1) Estrutura (sempre, via python3 + PyYAML): groups/name/rules/alert/expr/for/labels/annotations,
#    e rejeita qualquer regra sem o rotulo `familia` (sintoma|causa) ou sem `severity`.
# 2) Sintaxe e semantica PromQL: `promtool check rules` se instalado; senao via docker
#    (prom/prometheus:v3.1.0). Se nenhum dos dois estiver disponivel, sai com codigo 2.
# Uso: scripts/check-rules.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RULES_DIR="$ROOT/infra/prometheus/rules"
PROM_IMAGE="prom/prometheus:v3.1.0"

[ -d "$RULES_DIR" ] || { echo "Diretorio de regras nao encontrado: $RULES_DIR" >&2; exit 2; }
shopt -s nullglob
files=("$RULES_DIR"/*.yml)
shopt -u nullglob
[ "${#files[@]}" -gt 0 ] || { echo "Nenhum arquivo .yml em $RULES_DIR" >&2; exit 1; }

command -v python3 >/dev/null || { echo "python3 nao encontrado: nao da para validar a estrutura das regras." >&2; exit 2; }

# --- 1) Estrutura em Python (sem promtool) ---------------------------------------------------
python3 -I - "$RULES_DIR" <<'PY'
import glob
import os
import re
import sys

try:
    import yaml
except ImportError:
    print("PyYAML nao encontrado (python3 -m pip install pyyaml, ou apt install python3-yaml).", file=sys.stderr)
    sys.exit(2)

FAMILIAS = {"sintoma", "causa"}
DURACAO = re.compile(r"^([0-9]+(\.[0-9]+)?(ms|s|m|h|d|w|y))+$")
rules_dir = sys.argv[1]
errors = []
nomes = {}
total = 0

for path in sorted(glob.glob(os.path.join(rules_dir, "*.yml"))):
    arq = os.path.basename(path)
    try:
        with open(path, encoding="utf-8") as f:
            doc = yaml.safe_load(f)
    except yaml.YAMLError as e:
        errors.append(f"{arq}: YAML invalido: {e}")
        continue
    if not isinstance(doc, dict) or not isinstance(doc.get("groups"), list) or not doc["groups"]:
        errors.append(f"{arq}: falta a lista 'groups'")
        continue
    for gi, grupo in enumerate(doc["groups"]):
        loc = f"{arq}: groups[{gi}]"
        if not isinstance(grupo, dict) or not isinstance(grupo.get("name"), str):
            errors.append(f"{loc}: falta 'name'")
            continue
        if not isinstance(grupo.get("rules"), list) or not grupo["rules"]:
            errors.append(f"{loc} ({grupo['name']}): falta a lista 'rules'")
            continue
        for ri, regra in enumerate(grupo["rules"]):
            rloc = f"{arq}: {grupo['name']}[{ri}]"
            if not isinstance(regra, dict) or not isinstance(regra.get("alert"), str):
                errors.append(f"{rloc}: falta 'alert'")
                continue
            total += 1
            rloc = f"{arq}: {regra['alert']}"
            if regra["alert"] in nomes:
                errors.append(f"{rloc}: nome de alerta duplicado (tambem em {nomes[regra['alert']]})")
            nomes[regra["alert"]] = arq
            if not isinstance(regra.get("expr"), str) or not regra["expr"].strip():
                errors.append(f"{rloc}: falta 'expr'")
            if not isinstance(regra.get("for"), str) or not DURACAO.match(regra["for"]):
                errors.append(f"{rloc}: 'for' ausente ou invalido ({regra.get('for')!r})")
            labels = regra.get("labels")
            if not isinstance(labels, dict):
                errors.append(f"{rloc}: falta 'labels'")
                labels = {}
            if "familia" not in labels:
                errors.append(f"{rloc}: falta o rotulo 'familia' (obrigatorio)")
            elif labels["familia"] not in FAMILIAS:
                errors.append(f"{rloc}: familia invalida {labels['familia']!r} (use sintoma|causa)")
            if "severity" not in labels:
                errors.append(f"{rloc}: falta o rotulo 'severity'")
            anot = regra.get("annotations")
            if not isinstance(anot, dict) or not anot.get("summary") or not anot.get("description"):
                errors.append(f"{rloc}: 'annotations' deve ter summary e description")

if errors:
    print("FALHA na estrutura das regras:", file=sys.stderr)
    for e in errors:
        print(f"  - {e}", file=sys.stderr)
    sys.exit(1)
print(f"OK estrutura: {total} regras validas em {len(glob.glob(os.path.join(rules_dir, '*.yml')))} arquivos")
PY

# --- 1b) o job ops-control deve prefixar suas series com ops_ (fora dos paineis e regras da fintech) ---------
python3 -I - "$ROOT/infra/prometheus/prometheus.yml" <<'PY'
import sys

import yaml

with open(sys.argv[1], encoding="utf-8") as f:
    cfg = yaml.safe_load(f)
jobs = {j.get("job_name"): j for j in cfg.get("scrape_configs", [])}
job = jobs.get("ops-control")
if job is None:
    print("FALHA: job ops-control ausente em prometheus.yml", file=sys.stderr)
    sys.exit(1)
ok = any(
    r.get("target_label") == "__name__" and str(r.get("replacement", "")).startswith("ops_")
    for r in job.get("metric_relabel_configs", [])
)
if not ok:
    print("FALHA: o job ops-control precisa de metric_relabel_configs que prefixe __name__ com ops_", file=sys.stderr)
    sys.exit(1)
print("OK prometheus.yml: series do ops-control com prefixo ops_")
PY

# --- 2) promtool (local ou via docker) -------------------------------------------------------
if command -v promtool >/dev/null 2>&1; then
  echo "Rodando promtool local"
  promtool check rules "${files[@]}"
elif command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then
  echo "promtool ausente: rodando via docker ($PROM_IMAGE)"
  args=()
  for f in "${files[@]}"; do
    b="$(basename "$f")"
    args+=("/rules/$b")
  done
  docker run --rm --entrypoint promtool -v "$RULES_DIR:/rules:ro" "$PROM_IMAGE" check rules "${args[@]}"
else
  echo "promtool e docker indisponiveis: somente a validacao estrutural foi executada." >&2
  echo "Instale promtool ou inicie o docker para a checagem completa de PromQL." >&2
  exit 2
fi
echo "SUCCESS: regras validas"
