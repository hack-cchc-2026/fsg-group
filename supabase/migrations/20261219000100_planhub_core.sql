-- Apply once to a new Supabase project.
-- Auth is managed by Supabase. Business data is accessed only via the core.
begin;

create table public.profiles (
    id uuid primary key references auth.users(id) on delete restrict,
    username varchar(40) not null unique,
    email varchar(254) not null unique,
    password_hash varchar(255),
    administrator boolean not null default false,
    active boolean not null default true,
    constraint profiles_username_format check (username ~ '^[a-zA-Z0-9._-]{3,40}$'),
    constraint profiles_email_normalized check (email = lower(email)),
    constraint profiles_auth_only check (password_hash is null)
);

create table public.projects (
    id uuid primary key default gen_random_uuid(),
    parent_id uuid references public.projects(id) on delete restrict,
    name varchar(100) not null,
    description varchar(500),
    constraint projects_not_own_parent check (parent_id is null or parent_id <> id)
);

create table public.project_members (
    id uuid primary key default gen_random_uuid(),
    project_id uuid not null references public.projects(id) on delete restrict,
    profile_id uuid not null references public.profiles(id) on delete restrict,
    role varchar(32) not null,
    constraint project_members_unique unique (project_id, profile_id),
    constraint project_members_role check (role in ('RESPONSIBLE', 'ENGINEER', 'SUPERVISOR', 'FIELD', 'STAKEHOLDER'))
);

create table public.documents (
    id uuid primary key default gen_random_uuid(),
    project_id uuid not null references public.projects(id) on delete restrict,
    name varchar(100) not null,
    description varchar(500),
    revision_count integer not null default 0,
    constraint documents_revision_count check (revision_count >= 0)
);

create table public.document_versions (
    id uuid primary key default gen_random_uuid(),
    document_id uuid not null references public.documents(id) on delete restrict,
    revision_number integer not null,
    filename varchar(200) not null,
    message varchar(250) not null,
    author_id uuid not null references public.profiles(id) on delete restrict,
    created_at timestamptz not null default now(),
    storage_key varchar(255) not null unique,
    size_bytes bigint not null,
    constraint document_versions_number_unique unique (document_id, revision_number),
    constraint document_versions_document_id_unique unique (document_id, id),
    constraint document_versions_positive_number check (revision_number > 0),
    constraint document_versions_pdf_size check (size_bytes > 0 and size_bytes <= 20971520)
);

create table public.comments (
    id uuid primary key default gen_random_uuid(),
    document_id uuid not null references public.documents(id) on delete restrict,
    revision_id uuid,
    author_id uuid not null references public.profiles(id) on delete restrict,
    message varchar(2000) not null,
    created_at timestamptz not null default now(),
    constraint comments_version_in_document foreign key (document_id, revision_id)
        references public.document_versions(document_id, id) on delete restrict
);

create table public.saved_documents (
    id uuid primary key default gen_random_uuid(),
    profile_id uuid not null references public.profiles(id) on delete restrict,
    document_id uuid not null references public.documents(id) on delete restrict,
    constraint saved_documents_unique unique (profile_id, document_id)
);

create index projects_parent_idx on public.projects(parent_id);
create index project_members_profile_idx on public.project_members(profile_id);
create index documents_project_idx on public.documents(project_id);
create index document_versions_author_idx on public.document_versions(author_id);
create index comments_document_created_idx on public.comments(document_id, created_at);
create index comments_author_idx on public.comments(author_id);
create index saved_documents_document_idx on public.saved_documents(document_id);

-- Enforce the two-level MVP hierarchy even if somebody writes directly with SQL.
create function public.planhub_validate_project_depth()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
    if new.parent_id is not null then
        if exists (select 1 from public.projects where id = new.parent_id and parent_id is not null) then
            raise exception 'PlanHub: only two project levels are permitted';
        end if;
        if exists (select 1 from public.projects where parent_id = new.id) then
            raise exception 'PlanHub: an existing parent cannot become a subproject';
        end if;
    end if;
    return new;
end;
$$;

create trigger projects_depth before insert or update of parent_id on public.projects
for each row execute function public.planhub_validate_project_depth();

create function public.planhub_validate_document_project()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
    if not exists (select 1 from public.projects where id = new.project_id and parent_id is not null) then
        raise exception 'PlanHub: documents must belong to a subproject';
    end if;
    return new;
end;
$$;

create trigger documents_subproject before insert or update of project_id on public.documents
for each row execute function public.planhub_validate_document_project();

-- The browser and agent do not access the business tables through the Data API.
-- No RLS policies grant direct access. The trusted Spring Boot server uses JDBC.
alter table public.profiles enable row level security;
alter table public.projects enable row level security;
alter table public.project_members enable row level security;
alter table public.documents enable row level security;
alter table public.document_versions enable row level security;
alter table public.comments enable row level security;
alter table public.saved_documents enable row level security;

revoke all on table public.profiles, public.projects, public.project_members,
    public.documents, public.document_versions, public.comments, public.saved_documents
from public, anon, authenticated, service_role;

revoke all on function public.planhub_validate_project_depth() from public, anon, authenticated;
revoke all on function public.planhub_validate_document_project() from public, anon, authenticated;

-- Storage object contents never go into the business tables.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('plans', 'plans', false, 20971520, array['application/pdf'])
on conflict (id) do nothing;

do $$
begin
    if not exists (
        select 1 from storage.buckets
        where id = 'plans' and public = false
          and file_size_limit = 20971520
          and allowed_mime_types = array['application/pdf']::text[]
    ) then
        raise exception 'PlanHub: configure the plans bucket as private, PDF-only and 20 MB';
    end if;
end;
$$;

commit;
