#!/usr/bin/env bash
# Empacota o repositorio BankFake em um tar.gz para entrega (ex.: copia para D:\projetos).
# Uso: scripts/package.sh            -> /mnt/user-data/outputs/bankfake-academy.tar.gz
#      OUT=/tmp/pkg scripts/package.sh -> /tmp/pkg/bankfake-academy.tar.gz
#
# O arquivo contem a pasta fixa `bankfake-academy/` com .git incluido. Ficam de fora:
# target/ (build Maven), .superpowers/ (ferramentas locais), *.tar.gz (pacotes antigos) e node_modules/.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && git rev-parse --show-toplevel)"
PARENT="$(dirname "$ROOT")"
SRC_NAME="$(basename "$ROOT")"
TOP="bankfake-academy"
OUT_DIR="${OUT:-/mnt/user-data/outputs}"
OUT_FILE="$OUT_DIR/$TOP.tar.gz"

mkdir -p "$OUT_DIR"

# Os padroes sem barra casam qualquer componente do caminho (target em qualquer modulo, etc.).
# --transform renomeia a raiz para o nome fixo, caso o clone local tenha outro nome.
tar -C "$PARENT" \
    --exclude='target' \
    --exclude='.superpowers' \
    --exclude='*.tar.gz' \
    --exclude='node_modules' \
    --transform="s,^$SRC_NAME,$TOP," \
    -czf "$OUT_FILE" "$SRC_NAME"

LIST="$(mktemp)"
trap 'rm -f "$LIST"' EXIT
tar -tzf "$OUT_FILE" > "$LIST"

for required in "$TOP/docker-compose.yml" "$TOP/.git/HEAD"; do
    if ! grep -Fxq "$required" "$LIST"; then
        echo "ERRO: '$required' ausente em $OUT_FILE" >&2
        exit 1
    fi
done

echo "Pacote: $OUT_FILE"
echo "Tamanho: $(du -h "$OUT_FILE" | cut -f1) ($(stat -c %s "$OUT_FILE") bytes)"
echo "Primeiras entradas:"
head -n 10 "$LIST"
