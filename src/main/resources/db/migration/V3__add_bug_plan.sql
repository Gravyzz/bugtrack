ALTER TABLE releases
add constraint uq_releases_id_project unique (id, project_id);

alter table bugs
add column target_release_id UUID,
add column assignee_id UUID,
add column deadline DATE,
add column basis VARCHAR(2000),
add column blocks_release boolean not null default false,
add constraint fk_bugs_target_release_project
foreign key (target_release_id, project_id) REFERENCES releases(id, project_id),
add constraint fk_bugs_assignee_project
foreign key (assignee_id,project_id ) REFERENCES members(id, project_id);