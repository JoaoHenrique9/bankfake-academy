# Runner dos scripts de teste (smoke-e2e, chaos-e2e, measure-memory) dentro do Docker.
# Assim os scripts rodam igual no Windows, Linux e macOS, sem Git Bash, jq, curl ou make no host.
FROM alpine:3.20
RUN apk add --no-cache bash curl jq gawk coreutils grep sed procps docker-cli docker-cli-compose
WORKDIR /work
ENTRYPOINT ["bash"]
