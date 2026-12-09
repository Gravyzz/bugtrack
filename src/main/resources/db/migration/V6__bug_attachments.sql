CREATE TABLE bug_attachments (
    id UUID PRIMARY KEY,
    bug_id UUID NOT NULL REFERENCES bugs(id),
    filename VARCHAR(255) NOT NULL,
    media_type VARCHAR(64) NOT NULL,
    size_bytes INT NOT NULL CHECK (size_bytes BETWEEN 1 AND 20971520),
    created_at TIMESTAMPTZ NOT NULL,
    payload BYTEA NOT NULL CHECK (octet_length(payload) = size_bytes)
);

CREATE INDEX idx_bug_attachments_bug ON bug_attachments (bug_id, created_at, id);
