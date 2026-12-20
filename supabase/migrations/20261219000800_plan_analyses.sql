-- Uso exclusivo del backend con conexión JDBC. La clave de una extracción es la versión del PDF.
begin;
create table public.plan_analyses (
    version_id uuid primary key references public.document_versions(id) on delete cascade,
    lock_version bigint not null,
    document_id uuid not null references public.documents(id) on delete cascade,
    actor varchar(255) not null,
    created_at timestamptz not null,
    state varchar(255) not null,
    batch_id varchar(255),
    agent_document_id varchar(255),
    progress_json text,
    document_json text,
    preview_json text,
    bcf bytea,
    warning varchar(255)
);
create index plan_analyses_state_idx on public.plan_analyses(state);
create table public.plan_analysis_actions (
    id uuid primary key,
    version_id uuid not null references public.plan_analyses(version_id) on delete cascade,
    page integer not null check (page >= 1),
    actor varchar(255) not null,
    kind varchar(255) not null check (kind in ('review','ifc','chat')),
    created_at timestamptz not null,
    payload text not null
);
create index plan_analysis_actions_by_version on public.plan_analysis_actions(version_id, kind, created_at);
alter table public.plan_analyses enable row level security;
alter table public.plan_analysis_actions enable row level security;
revoke all on public.plan_analyses, public.plan_analysis_actions from anon, authenticated;
commit;
