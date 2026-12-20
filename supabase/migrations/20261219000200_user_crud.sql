-- Make Supabase Auth account deletion remove its linked profile atomically.
-- Existing business foreign keys still protect the user's historical data.
begin;

alter table public.profiles
    drop constraint profiles_id_fkey,
    add constraint profiles_id_fkey foreign key (id) references auth.users(id) on delete cascade;

commit;
