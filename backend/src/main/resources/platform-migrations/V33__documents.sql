create table adm_document (
    code text primary key check (code ~ '^[a-z][a-z0-9-]{1,59}$'),
    created_at timestamptz not null default now()
);
create table adm_document_revision (
    code text references adm_document,
    version integer not null check (version > 0),
    title text not null,
    body text not null,
    parent text references adm_document,
    position integer not null,
    archived boolean not null,
    reason text not null,
    created_at timestamptz not null default now(),
    primary key (code, version),
    check (parent <> code)
);
create trigger keep before update or delete on adm_document_revision for each row execute function req_refuse();
create trigger keep_all before truncate on adm_document_revision for each statement execute function req_refuse();
create trigger keep before update or delete on adm_document for each row execute function req_refuse();
revoke update, delete on adm_document_revision, adm_document from app_runtime;

create view adm_document_current as
select distinct on (code) * from adm_document_revision order by code, version desc;

alter table req_change_entry add column document text references adm_document;
alter table req_change_entry drop constraint req_change_entry_entity_check;
alter table req_change_entry add constraint req_change_entry_entity_check
    check (entity in ('item','link','module','release','service','menu','screen','doc','document'));
alter table req_change_entry drop constraint req_change_entry_check;
alter table req_change_entry add constraint req_change_entry_check
    check (num_nonnulls(item_id,link_id,module_id,release_id,service,menu,screen,doc,document) = 1);

create function adm_document_record() returns trigger language plpgsql as $$
declare
    previous adm_document_revision;
begin
    select * into previous from adm_document_revision where code = new.code order by version desc limit 1;
    insert into req_change_entry(change_id,entity,document,field,old_value,new_value)
    select req_current_change(),'document',new.code,k,old_text,new_text from (values
        ('title',previous.title,new.title),
        ('page.md',previous.body,new.body),
        ('parent',previous.parent,new.parent),
        ('position',previous.position::text,new.position::text),
        ('archived',previous.archived::text,new.archived::text)
    ) as fields(k,old_text,new_text) where old_text is distinct from new_text;
    return new;
end
$$;
create trigger record_change before insert on adm_document_revision for each row execute function adm_document_record();
