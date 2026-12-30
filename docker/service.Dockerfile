# syntax=docker/dockerfile:1
#
# Imagem genérica dos serviços BankFake.
# Uso: docker build -f docker/service.Dockerfile --build-arg MODULE=services/account-service -t bankfake/account-service .
#
# Estágios:
#   build   - Maven compila apenas o módulo pedido (e suas dependências internas) e
#             extrai as camadas do Spring Boot.
#   agent   - baixa o agente OpenTelemetry Java (estágio pequeno, separado do runtime).
#   runtime - JRE enxuta, usuário não-root, camadas copiadas da menos para a mais volátil.
#
# Otimização futura (não implementada): AppCDS (-XX:SharedArchiveFile / -XX:+AutoCreateSharedArchive)
# para reduzir o tempo de startup e a memória de metaspace.
# HEALTHCHECK: intencionalmente ausente. O Compose define o healthcheck por serviço
# (endpoint do actuator). A JRE não traz curl; essa escolha é tratada na Task 12.

ARG OTEL_AGENT_VERSION=2.34.0

# ---------------------------------------------------------------------------
# Estágio 1: build Maven (somente o módulo solicitado e suas dependências)
# ---------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS build
ARG MODULE
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    mvn -B -q -pl "${MODULE}" -am -Dmaven.test.skip=true package

# Localiza o jar executável gerado pelo spring-boot-maven-plugin (repackage),
# ignorando o *.jar.original, e grava em local fixo para os próximos estágios.
RUN set -e; \
    jar=$(ls "${MODULE}"/target/*-SNAPSHOT.jar); \
    mkdir -p /out; \
    cp "${jar}" /out/app.jar; \
    java -Djarmode=tools -jar /out/app.jar extract --layers --destination /out/extracted

# ---------------------------------------------------------------------------
# Estágio 2: agente OpenTelemetry (fora do runtime para não inflar a imagem)
# ---------------------------------------------------------------------------
FROM alpine:3.20 AS agent
ARG OTEL_AGENT_VERSION
ADD https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v${OTEL_AGENT_VERSION}/opentelemetry-javaagent.jar /otel/agent.jar
RUN chmod 0644 /otel/agent.jar

# ---------------------------------------------------------------------------
# Estágio 3: runtime
# ---------------------------------------------------------------------------
FROM eclipse-temurin:21-jre AS runtime

# Usuário não-root com UID/GID fixos (verificável por runAsNonRoot no Kubernetes/Compose).
RUN groupadd --system --gid 10001 app \
 && useradd --system --uid 10001 --gid app --no-create-home --home-dir /app app

WORKDIR /app

# Camadas do Spring Boot, da menos para a mais volátil: o cache sobrevive
# a mudanças apenas no código da aplicação.
COPY --from=build /out/extracted/dependencies/ ./
COPY --from=build /out/extracted/spring-boot-loader/ ./
COPY --from=build /out/extracted/snapshot-dependencies/ ./
COPY --from=build /out/extracted/application/ ./

COPY --from=agent /otel/agent.jar /otel/agent.jar
COPY --chmod=0755 docker/entrypoint.sh /usr/local/bin/entrypoint.sh

# Padrão de JVM enxuta. Sem -XX:+ExitOnOutOfMemoryError de propósito:
# o cenário de vazamento de memória (Fase 2) precisa de OOMKilled real pelo limite do container.
# Orçamento, medido com Native Memory Tracking no transfer-service a 200 req/s: ~260 MB fora do heap (metaspace e
# classes ~140, símbolos ~46, código ~31, threads, compilador; boa parte é do agente OTel). Com heap de 256m a soma
# passava do mem_limit só com tráfego normal. O heap vivo fica em torno de 70 MB, então 176m sobra.
ENV JAVA_OPTS="-Xmx176m -XX:+UseSerialGC -XX:MaxMetaspaceSize=192m -XX:ReservedCodeCacheSize=48m -Xss512k"

# O glibc cria até 8 arenas de malloc por CPU, e a memória nativa da JVM se espalha por elas. Duas bastam aqui e
# deixam o consumo parecido em máquinas com poucos ou muitos núcleos.
ENV MALLOC_ARENA_MAX=2

# Exportação OpenTelemetry padrão (o Compose sobrescreve o que for específico por serviço,
# como OTEL_SERVICE_NAME). Spans enviados a cada 1 s (o padrão é 5 s): as rajadas de 5 s passavam do limite por segundo
# da amostragem do coletor e descartavam traces mesmo com pouca carga.
ENV OTEL_BSP_SCHEDULE_DELAY=1000 \
    OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318 \
    OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf \
    OTEL_INSTRUMENTATION_LOGBACK_APPENDER_EXPERIMENTAL_CAPTURE_MDC_ATTRIBUTES=requestId,userId \
    OTEL_LOGS_EXPORTER=otlp \
    OTEL_METRICS_EXPORTER=none \
    OTEL_PROPAGATORS=tracecontext,baggage \
    OTEL_TRACES_EXPORTER=otlp

USER 10001:10001

ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
