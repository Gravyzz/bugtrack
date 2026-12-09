ALTER TABLE bugs
    ADD COLUMN fixed_release_id UUID,
    ADD COLUMN reopen_count INT NOT NULL DEFAULT 0 CHECK (reopen_count >= 0),
    ADD CONSTRAINT fk_bugs_fixed_release_project
        FOREIGN KEY (fixed_release_id, project_id) REFERENCES releases (id, project_id);

CREATE INDEX idx_bugs_target_release ON bugs (target_release_id, id);
