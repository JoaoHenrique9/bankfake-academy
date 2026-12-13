CREATE TABLE active_faults (
    id            TEXT    PRIMARY KEY,
    fault_id      TEXT    NOT NULL,
    params_json   TEXT    NOT NULL,
    started_at    INTEGER NOT NULL,
    expires_at    INTEGER,
    state         TEXT    NOT NULL,
    recovery_json TEXT    NOT NULL
);

CREATE INDEX idx_active_faults_state ON active_faults (state);
