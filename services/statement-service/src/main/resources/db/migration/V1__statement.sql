CREATE TABLE statement_entries (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id    VARCHAR(100)  NOT NULL,
    account_id  VARCHAR(100)  NOT NULL,
    entry_type  VARCHAR(10)   NOT NULL CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    amount      NUMERIC(19,2) NOT NULL,
    transfer_id VARCHAR(100)  NOT NULL,
    occurred_at TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_statement_event_type UNIQUE (event_id, entry_type)
);

CREATE INDEX idx_statement_account_time ON statement_entries (account_id, occurred_at DESC);
