-- Remove documents from the repository while retaining their version history.
alter table public.documents add column if not exists deleted_at timestamptz;
