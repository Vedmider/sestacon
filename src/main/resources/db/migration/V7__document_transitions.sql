-- dylext S5.25: who moved a document between approval states, and when.
CREATE TABLE IF NOT EXISTS document_transitions (
    id          BIGSERIAL PRIMARY KEY,
    document_id TEXT        NOT NULL,
    from_status TEXT        NOT NULL,
    to_status   TEXT        NOT NULL,
    by_roles    TEXT        NOT NULL,
    at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS document_transitions_doc_idx ON document_transitions (document_id, id);
