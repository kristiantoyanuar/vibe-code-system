-- Services join the change record: creation, every draft file as it was and as it became, which version runs, and
-- deletion. Triggers write it, as for requirements. A service is named by text, not by reference, because one that
-- was never deployed can be deleted and its history stays.
alter table req_change_entry add column service text;
alter table req_change_entry drop constraint req_change_entry_entity_check;
alter table req_change_entry add constraint req_change_entry_entity_check
    check (entity in ('item', 'link', 'module', 'release', 'service'));
alter table req_change_entry drop constraint req_change_entry_check;
alter table req_change_entry add constraint req_change_entry_check
    check (num_nonnulls(item_id, link_id, module_id, release_id, service) = 1);

create index req_change_entry_service on req_change_entry (service);

create function adm_service_record_entry(name text, field text, old_value text, new_value text) returns void
        language plpgsql as $$
begin
    if old_value is distinct from new_value then
        insert into req_change_entry (change_id, entity, service, field, old_value, new_value)
        values (req_current_change(), 'service', name, field, old_value, new_value);
    end if;
end
$$;

create function adm_service_record() returns trigger language plpgsql as $$
begin
    if tg_op = 'INSERT' then
        perform adm_service_record_entry(new.name, 'service', null, 'created');
    elsif tg_op = 'UPDATE' then
        perform adm_service_record_entry(new.name, 'running version', old.live_version::text, new.live_version::text);
    else
        perform adm_service_record_entry(old.name, 'service', 'never deployed', null);
    end if;
    return null;
end
$$;

create trigger record_change after insert or delete or update of live_version on adm_service
    for each row execute function adm_service_record();

-- The field is the file's name.
create function adm_service_file_record() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        perform adm_service_record_entry(old.service, old.path, old.content, null);
    elsif tg_op = 'INSERT' then
        perform adm_service_record_entry(new.service, new.path, null, new.content);
    else
        perform adm_service_record_entry(new.service, new.path, old.content, new.content);
    end if;
    return null;
end
$$;

create trigger record_change after insert or update or delete on adm_service_file
    for each row execute function adm_service_file_record();

-- Services that exist already: record how they stand now.
do $$
declare
    baseline bigint;
begin
    if exists (select 1 from adm_service) then
        insert into req_change (reason)
        values ('Starting point when service changes began to be recorded; earlier ones are unknown')
        returning id into baseline;

        insert into req_change_entry (change_id, entity, service, field, new_value)
        select baseline, 'service', s.name, f.field, f.value
        from adm_service s
        cross join lateral (values (1, 'service', 'created'), (2, 'running version', s.live_version::text))
            f (position, field, value)
        where f.value is not null
        order by s.name, f.position;

        insert into req_change_entry (change_id, entity, service, field, new_value)
        select baseline, 'service', service, path, content from adm_service_file order by service, path;
    end if;
end
$$;
