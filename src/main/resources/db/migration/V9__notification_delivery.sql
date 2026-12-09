ALTER TABLE notifications
    ADD COLUMN email_pending BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN email_attempts INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN email_next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN email_sent_at TIMESTAMPTZ;
ALTER TABLE notifications ALTER COLUMN email_pending SET DEFAULT true;
CREATE INDEX idx_notifications_email_queue ON notifications(email_next_attempt_at) WHERE email_pending = true;
CREATE INDEX idx_notifications_unread ON notifications(recipient_id, created_at DESC) WHERE is_read = false;
CREATE TABLE bug_reminders (
    bug_id UUID NOT NULL REFERENCES bugs(id),
    recipient_id UUID NOT NULL REFERENCES members(id),
    reminder_date DATE NOT NULL,
    kind VARCHAR(30) NOT NULL CHECK (kind IN ('DEADLINE_TOMORROW', 'OVERDUE')),
    PRIMARY KEY (bug_id, recipient_id, reminder_date, kind)
);

UPDATE notifications n SET project_id = b.project_id FROM bugs b
WHERE n.bug_id = b.id AND n.project_id IS NULL;
ALTER TABLE notifications ALTER COLUMN project_id SET NOT NULL;

CREATE TABLE release_events (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    release_id UUID NOT NULL,
    actor_id UUID NOT NULL REFERENCES members(id),
    created_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (release_id, project_id) REFERENCES releases(id, project_id)
);
