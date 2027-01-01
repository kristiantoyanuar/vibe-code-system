-- The logo, favicon and sign-in picture (docs/customization-design.md). A picture is named by the SHA-256 of its
-- bytes; the appearance settings hold that name, so that an earlier version brings its pictures back.

create table adm_appearance_image (
    id         text primary key check (id ~ '^[0-9a-f]{64}$'),
    type       text not null,
    content    bytea not null,
    created_at timestamptz not null default now()
);

create trigger keep before update or delete on adm_appearance_image for each row execute function req_refuse();
create trigger keep_all before truncate on adm_appearance_image execute function req_refuse();
revoke update, delete on adm_appearance_image from app_runtime;
