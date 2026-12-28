# Banco externo (SPI) simulado com WireMock standalone.
# Porta interna 8080; o Compose mapeia host 8086 -> 8080 e o Toxiproxy fica na 18086.
FROM wiremock/wiremock:3.10.0

# Mapeamentos (POST /spi/payments -> 200 ACCEPTED, delay fixo de 80 ms).
COPY mappings/ /home/wiremock/mappings/

# A entrypoint da imagem repassa JAVA_OPTS para a JVM (heap limitada a 96 MB).
ENV JAVA_OPTS="-Xmx96m"

EXPOSE 8080

# Healthcheck via endpoint admin do WireMock. A imagem oficial pode nao trazer curl;
# tenta curl e, em seguida, wget (busybox). Se nenhum existir na imagem, o healthcheck
# falha: nesse caso o Compose deve usar outra ferramenta ou desabilitar o check.
HEALTHCHECK --interval=5s --timeout=3s --start-period=10s --retries=10 \
  CMD sh -c 'curl -fsS http://localhost:8080/__admin/health >/dev/null 2>&1 || wget -q -O /dev/null http://localhost:8080/__admin/health'

# Sem o diario de requisicoes: o WireMock guarda todas na heap, sem limite, e uma carga longa mata o container.
CMD ["--port", "8080", "--disable-banner", "--no-request-journal"]
