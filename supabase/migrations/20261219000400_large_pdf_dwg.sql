-- Support PDF and DWG up to 10 GiB at the application/database level.
begin;

alter table public.document_versions
    drop constraint if exists document_versions_pdf_size,
    drop constraint if exists document_versions_file_size,
    add constraint document_versions_file_size check (size_bytes > 0 and size_bytes <= 10737418240);

alter table public.documents add column if not exists file_type varchar(3);
update public.documents d
set file_type = case when lower(v.filename) like '%.dwg' then 'DWG' else 'PDF' end
from public.document_versions v
where d.id = v.document_id and d.revision_count = v.revision_number and d.file_type is null;

-- Inherit the project's global maximum. The Free plan limits each file to 50 MB.
-- For files up to 10 GB, configure the project's global Storage limit on a paid plan.
update storage.buckets
set file_size_limit = null,
    allowed_mime_types = array['application/pdf', 'image/vnd.dwg']
where id = 'plans';

commit;
