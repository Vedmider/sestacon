-- S5.13: each Dylext instance numbers its outbox from 1, so the inbox cursor is per source.
ALTER TABLE inbox_events ADD COLUMN IF NOT EXISTS source TEXT NOT NULL DEFAULT 'dylext';
ALTER TABLE inbox_events DROP CONSTRAINT IF EXISTS inbox_events_pkey;
-- seq clashes from a second instance before V6 cannot be attributed; keep the first processed row
DELETE FROM inbox_events a USING inbox_events b
 WHERE a.source = b.source AND a.seq = b.seq AND (a.processed_at, a.event_id) > (b.processed_at, b.event_id);
ALTER TABLE inbox_events ADD CONSTRAINT inbox_events_pkey PRIMARY KEY (source, seq);
CREATE UNIQUE INDEX IF NOT EXISTS inbox_events_source_event_id ON inbox_events (source, event_id);
