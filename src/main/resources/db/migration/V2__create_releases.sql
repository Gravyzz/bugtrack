CREATE TABLE releases (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL references projects(id),
    version VARCHAR(40) NOT NULL check (bit_length(trim(version)) >0 ),
    planned_date DATE not null,
    released_at timestamp with time zone,
    unique (project_id, version)
);