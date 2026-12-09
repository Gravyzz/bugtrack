ALTER TABLE members ADD COLUMN revision BIGINT NOT NULL DEFAULT 0;

CREATE TABLE invitations (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    creator_id UUID NOT NULL REFERENCES members(id),
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked BOOLEAN NOT NULL DEFAULT false,
    CHECK (expires_at > created_at)
);
CREATE TABLE invitation_roles (
    invitation_id UUID NOT NULL REFERENCES invitations(id),
    role VARCHAR(20) NOT NULL CHECK (role IN ('MANAGER','TESTER','DEVELOPER','OBSERVER')),
    PRIMARY KEY (invitation_id, role)
);
CREATE INDEX idx_invitations_project ON invitations(project_id);

CREATE TABLE membership_events (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    actor_id UUID NOT NULL REFERENCES members(id),
    member_id UUID NOT NULL REFERENCES members(id),
    action VARCHAR(50) NOT NULL,
    before_roles TEXT NOT NULL,
    after_roles TEXT NOT NULL,
    reason VARCHAR(2000),
    created_at TIMESTAMPTZ NOT NULL
);

ALTER TABLE notifications ALTER COLUMN bug_id DROP NOT NULL;
ALTER TABLE notifications ADD COLUMN project_id UUID REFERENCES projects(id);
ALTER TABLE notifications ADD CONSTRAINT notification_target
    CHECK (bug_id IS NOT NULL OR project_id IS NOT NULL);
