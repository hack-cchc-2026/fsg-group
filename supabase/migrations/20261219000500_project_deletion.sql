-- Hide deleted projects and their descendants without removing business history.
alter table public.projects add column if not exists deleted_at timestamptz;
