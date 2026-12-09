CREATE TABLE fixes (
    id UUID PRIMARY KEY,
    bug_id UUID NOT NULL REFERENCES bugs(id),
    author_id UUID NOT NULL REFERENCES members(id),
    release_id UUID NOT NULL REFERENCES releases(id),
    ordinal INTEGER NOT NULL CHECK (ordinal > 0),
    description VARCHAR(5000) NOT NULL CHECK (length(trim(description)) > 0),
    submitted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    reviewer_id UUID REFERENCES members(id),
    reviewed_at TIMESTAMP WITH TIME ZONE,
    accepted BOOLEAN,
    review_comment VARCHAR(2000),
    UNIQUE (bug_id, ordinal)
);

CREATE TABLE fix_links (
    fix_id UUID NOT NULL REFERENCES fixes(id),
    position INTEGER NOT NULL CHECK (position BETWEEN 0 AND 19),
    url VARCHAR(2048) NOT NULL,
    PRIMARY KEY (fix_id, position)
);

CREATE TABLE notifications (
    id UUID PRIMARY KEY,
    recipient_id UUID NOT NULL REFERENCES members(id),
    bug_id UUID NOT NULL REFERENCES bugs(id),
    event VARCHAR(50) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    is_read BOOLEAN NOT NULL DEFAULT false
);
CREATE INDEX idx_notifications_recipient ON notifications(recipient_id, created_at);
