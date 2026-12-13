CREATE TABLE fraud_checks (
    id         BIGSERIAL     PRIMARY KEY,
    account_id VARCHAR(100)  NOT NULL,
    amount     NUMERIC(19,2) NOT NULL,
    score      INT           NOT NULL,
    decision   VARCHAR(10)   NOT NULL,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE INDEX idx_fraud_checks_account ON fraud_checks (account_id, created_at);
