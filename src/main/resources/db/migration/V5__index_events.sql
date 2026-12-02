-- S4.8: idempotent consumption of Dylext repo.index.updated events and per-repo reconciliation watermarks.
CREATE TABLE IF NOT EXISTS inbox_events (
    event_id     TEXT PRIMARY KEY,
    seq          BIGINT NOT NULL,
    repo         TEXT NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS sync_watermarks (
    repo             TEXT PRIMARY KEY,
    last_seq         BIGINT NOT NULL,
    last_snapshot_id TEXT NOT NULL,
    last_revision    TEXT NOT NULL,
    gap              BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
