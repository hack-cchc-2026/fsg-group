-- Revisión previa de una versión. Guarda el PDF propuesto, su lectura y la comparación con la versión
-- vigente hasta que alguien confirma o descarta la subida. Uso exclusivo del backend con conexión JDBC.
begin;
create table public.plan_version_reviews (
    id uuid primary key,
    lock_version bigint not null,
    document_id uuid not null references public.documents(id) on delete cascade,
    base_version_id uuid not null references public.document_versions(id) on delete cascade,
    version_id uuid references public.document_versions(id) on delete set null,
    actor varchar(255) not null,
    created_at timestamptz not null,
    state varchar(255) not null,
    filename varchar(255) not null,
    storage_key varchar(255) not null,
    size_bytes bigint not null,
    message varchar(250) not null,
    batch_id varchar(255),
    agent_document_id varchar(255),
    progress_json text,
    document_json text,
    preview_json text,
    bcf bytea,
    comparison_json text,
    warning varchar(255)
);
create index plan_version_reviews_by_document on public.plan_version_reviews(document_id, created_at);
create index plan_version_reviews_by_version on public.plan_version_reviews(version_id);
create index plan_version_reviews_state_idx on public.plan_version_reviews(state);
alter table public.plan_version_reviews enable row level security;
revoke all on public.plan_version_reviews from anon, authenticated;
commit;
