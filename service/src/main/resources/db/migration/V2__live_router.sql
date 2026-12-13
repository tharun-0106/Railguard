-- Live router tables (DESIGN §12). The router keeps its state in memory and rebuilds it from these
-- rows on startup; *_seq columns record the order the router observed things in, which a rebuild
-- replays exactly.

CREATE TABLE payment_intents (
    intent_id    BIGINT      PRIMARY KEY CHECK (intent_id > 0),
    method       TEXT        NOT NULL,
    amount_paise BIGINT      NOT NULL CHECK (amount_paise > 0),
    amount_band  INT         NOT NULL CHECK (amount_band >= 0),
    bank         TEXT        NOT NULL,
    state        TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL
);
CREATE INDEX payment_intents_open ON payment_intents (intent_id)
    WHERE state NOT IN ('SUCCEEDED', 'FAILED_DEFINITE');

CREATE TABLE attempts (
    attempt_id     BIGINT      PRIMARY KEY,
    intent_id      BIGINT      NOT NULL REFERENCES payment_intents (intent_id),
    attempt_number INT         NOT NULL CHECK (attempt_number >= 1),
    attempt_key    TEXT        NOT NULL UNIQUE,
    psp            TEXT        NOT NULL,
    bank           TEXT        NOT NULL,
    method         TEXT        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL,
    -- the PSP's synchronous answer: final, PENDING or TIMEOUT
    response_kind  TEXT,
    response_code  TEXT,
    responded_at   TIMESTAMPTZ,
    latency_ms     BIGINT      CHECK (latency_ms >= 0),
    response_seq   BIGINT      UNIQUE,
    -- the final outcome of an indeterminate attempt, learned by webhook or status check
    final_kind     TEXT,
    final_code     TEXT,
    final_source   TEXT,
    final_at       TIMESTAMPTZ,
    final_seq      BIGINT      UNIQUE,
    UNIQUE (intent_id, attempt_number)
);
CREATE INDEX attempts_responded_at ON attempts (responded_at);
CREATE INDEX attempts_final_at ON attempts (final_at);

CREATE TABLE decisions (
    attempt_id  BIGINT           PRIMARY KEY REFERENCES attempts (attempt_id),
    policy      TEXT             NOT NULL,
    chosen_psp  TEXT             NOT NULL,
    -- R7: every decision records a propensity in (0, 1]
    propensity  DOUBLE PRECISION NOT NULL CHECK (propensity > 0 AND propensity <= 1),
    candidates  JSONB            NOT NULL,
    reason      TEXT             NOT NULL,
    decided_at  TIMESTAMPTZ      NOT NULL
);

CREATE TABLE status_checks (
    -- the router's sequence number when the check was sent
    check_id           BIGINT      PRIMARY KEY,
    attempt_id         BIGINT      NOT NULL REFERENCES attempts (attempt_id),
    psp                TEXT        NOT NULL,
    bank               TEXT        NOT NULL,
    customer_initiated BOOLEAN     NOT NULL,
    sent_at            TIMESTAMPTZ NOT NULL,
    -- the final outcome's kind (SUCCESS, BUSINESS_DECLINE, TECHNICAL_DECLINE), STILL_PENDING or
    -- UNAVAILABLE; null until the status API answers. result_code is the decline code, if any.
    result             TEXT,
    result_code        TEXT,
    answered_at        TIMESTAMPTZ
);
CREATE INDEX status_checks_sent_at ON status_checks (sent_at);
CREATE INDEX status_checks_attempt ON status_checks (attempt_id);

CREATE TABLE webhook_events (
    psp           TEXT        NOT NULL,
    event_id      TEXT        NOT NULL,
    attempt_id    BIGINT      NOT NULL REFERENCES attempts (attempt_id),
    outcome_kind  TEXT        NOT NULL,
    outcome_code  TEXT,
    received_at   TIMESTAMPTZ NOT NULL,
    applied       BOOLEAN     NOT NULL,
    PRIMARY KEY (psp, event_id)
);
CREATE INDEX webhook_events_unapplied ON webhook_events (attempt_id) WHERE NOT applied;
