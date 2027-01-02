-- Pictures of the document pages (docs/documents-reader-plan.md). A picture is named by the SHA-256 of its bytes,
-- which a page holds as ![text](image:<id>), so that an old revision keeps its pictures.

create table adm_document_image (
    id         text primary key check (id ~ '^[0-9a-f]{64}$'),
    type       text not null,
    content    bytea not null,
    added_by   text not null,
    created_at timestamptz not null default now()
);

create trigger keep before update or delete on adm_document_image for each row execute function req_refuse();
create trigger keep_all before truncate on adm_document_image for each statement execute function req_refuse();
revoke update, delete on adm_document_image from app_runtime;
