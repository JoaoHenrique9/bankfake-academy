CREATE TABLE accounts (
    id            UUID          PRIMARY KEY,
    owner_user_id VARCHAR(100)  NOT NULL,
    balance       NUMERIC(19,2) NOT NULL CHECK (balance >= 0)
);

CREATE INDEX idx_accounts_owner ON accounts (owner_user_id);
