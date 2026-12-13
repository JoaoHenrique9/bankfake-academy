CREATE TABLE transfers (
    id              UUID          PRIMARY KEY,
    from_account_id VARCHAR(100)  NOT NULL,
    to_account_id   VARCHAR(100)  NOT NULL,
    amount          NUMERIC(19,2) NOT NULL,
    interbank       BOOLEAN       NOT NULL,
    status          VARCHAR(20)   NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL
);

CREATE INDEX idx_transfers_from ON transfers (from_account_id);
