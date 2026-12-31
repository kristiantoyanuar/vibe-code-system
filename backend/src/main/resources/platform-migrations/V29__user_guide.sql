-- The user guide: how to do each task, written through MCP (docs/admin-information-architecture.md, section 4).
-- A page is named by its code. Each save is a version that records the version of every requirement it explains, so
-- that a later change to one shows the page as out of date. Versions are only added.

create table adm_doc_page (
    code       text primary key check (code ~ '^[a-z][a-z0-9-]{1,59}$'),
    removed_at timestamptz,
    created_at timestamptz not null default now()
);

create table adm_doc_page_version (
    page         text not null references adm_doc_page,
    version      integer not null check (version > 0),
    title        text not null,
    module_id    bigint references module,
    position     integer not null,
    body         text not null,
    requirements jsonb not null,
    reason       text not null,
    created_at   timestamptz not null default now(),
    primary key (page, version)
);

create trigger keep before update or delete on adm_doc_page_version for each row execute function req_refuse();
create trigger keep_all before truncate on adm_doc_page_version execute function req_refuse();
create trigger keep before delete on adm_doc_page for each row execute function req_refuse();
revoke update, delete on adm_doc_page_version from app_runtime;

-- Guide pages join the change record.
alter table req_change_entry add column doc text;
alter table req_change_entry drop constraint req_change_entry_entity_check;
alter table req_change_entry add constraint req_change_entry_entity_check
    check (entity in ('item', 'link', 'module', 'release', 'service', 'menu', 'screen', 'doc'));
alter table req_change_entry drop constraint req_change_entry_check;
alter table req_change_entry add constraint req_change_entry_check
    check (num_nonnulls(item_id, link_id, module_id, release_id, service, menu, screen, doc) = 1);
create index req_change_entry_doc on req_change_entry (doc);

create function adm_doc_record_entry(name text, field text, old_value text, new_value text) returns void
        language plpgsql as $$
begin
    if old_value is distinct from new_value then
        insert into req_change_entry (change_id, entity, doc, field, old_value, new_value)
        values (req_current_change(), 'doc', name, field, old_value, new_value);
    end if;
end
$$;

create function adm_doc_version_record() returns trigger language plpgsql as $$
declare
    previous adm_doc_page_version;
begin
    select * into previous from adm_doc_page_version where page = new.page order by version desc limit 1;
    perform adm_doc_record_entry(new.page, 'title', previous.title, new.title);
    perform adm_doc_record_entry(new.page, 'module', (select code from module where id = previous.module_id),
            (select code from module where id = new.module_id));
    perform adm_doc_record_entry(new.page, 'page.md', previous.body, new.body);
    perform adm_doc_record_entry(new.page, 'requirements', previous.requirements::text, new.requirements::text);
    return new;
end
$$;

create trigger record_change before insert on adm_doc_page_version
    for each row execute function adm_doc_version_record();

create function adm_doc_page_record() returns trigger language plpgsql as $$
begin
    if old.removed_at is null and new.removed_at is not null then
        perform adm_doc_record_entry(new.code, 'page', 'present', 'removed');
    elsif old.removed_at is not null and new.removed_at is null then
        perform adm_doc_record_entry(new.code, 'page', 'removed', 'present');
    end if;
    return null;
end
$$;

create trigger record_change after update on adm_doc_page
    for each row execute function adm_doc_page_record();
