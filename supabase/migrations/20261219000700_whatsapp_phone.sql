alter table public.profiles add column if not exists phone varchar(16);

alter table public.profiles drop constraint if exists profiles_phone_format;
alter table public.profiles add constraint profiles_phone_format
    check (phone is null or phone ~ '^\+[1-9][0-9]{7,14}$');
