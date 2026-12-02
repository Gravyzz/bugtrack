ALTER TABLE bugs
    ADD COLUMN resolution VARCHAR(20),
    ADD COLUMN related_bug_id UUID,
    ADD CONSTRAINT uq_bugs_id_project UNIQUE (id, project_id),
    ADD CONSTRAINT fk_bugs_related_bug_project FOREIGN KEY (related_bug_id, project_id)
    REFERENCES bugs (id, project_id),
    ADD CONSTRAINT ck_bugs_related_bug_not_self CHECK (related_bug_id <> id),
    ADD CONSTRAINT ck_bugs_resolution CHECK ((status <> 'REJECTED' OR (resolution IS NOT NULL AND resolution IN
    ('DUPLICATE','CANNOT_REPRODUCE','NOT_A_BUG','WONT_FIX'))) AND (status <> 'REJECTED' OR resolution <> 'DUPLICATE'
    OR related_bug_id IS NOT NULL));