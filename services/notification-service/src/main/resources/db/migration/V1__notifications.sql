CREATE TABLE notifications (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id   VARCHAR(100) NOT NULL,
    account_id VARCHAR(100) NOT NULL,
    type       VARCHAR(30)  NOT NULL CHECK (type IN ('TRANSFER_COMPLETED', 'TRANSFER_FAILED')),
    message    VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_notifications_event UNIQUE (event_id)
);

CREATE INDEX idx_notifications_account_time ON notifications (account_id, created_at DESC);
