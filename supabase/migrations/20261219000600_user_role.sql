alter table public.profiles add column if not exists user_role varchar(32);

alter table public.profiles drop constraint if exists profiles_user_role_check;
alter table public.profiles add constraint profiles_user_role_check
    check (user_role is null or user_role in ('ADMIN', 'RESPONSIBLE', 'ENGINEER', 'SUPERVISOR', 'FIELD', 'STAKEHOLDER'));

update public.profiles set user_role = 'ADMIN' where administrator and user_role is null;
