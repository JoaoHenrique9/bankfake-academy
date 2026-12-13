-- Executado uma vez, na primeira inicialização do volume, no banco bankfake.
-- Um Postgres, um schema por serviço (cada serviço usa currentSchema=<schema>).

CREATE SCHEMA IF NOT EXISTS account;
CREATE SCHEMA IF NOT EXISTS fraud;
CREATE SCHEMA IF NOT EXISTS transfer;
CREATE SCHEMA IF NOT EXISTS statement;
CREATE SCHEMA IF NOT EXISTS notification;

-- Estatísticas de consultas para o painel de Postgres (shared_preload_libraries no command).
CREATE EXTENSION IF NOT EXISTS pg_stat_statements;
