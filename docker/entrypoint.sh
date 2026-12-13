#!/bin/sh
# Inicia o serviço com o agente OpenTelemetry. $JAVA_OPTS é propositalmente
# sem aspas para que as opções sejam separadas por espaço.
set -e

# shellcheck disable=SC2086
exec java $JAVA_OPTS -javaagent:/otel/agent.jar -jar /app/app.jar "$@"
