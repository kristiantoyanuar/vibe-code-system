-- Priority and release say when something is wanted, not what it says: changing them makes no new version.
-- The change record keeps their history.
create table req_release (
    id       bigserial primary key,
    code     text not null unique check (code ~ '^[A-Z][A-Z0-9.-]{0,29}$' and code <> 'NONE'),
    name     text not null,
    position integer not null
);

alter table req_item add column priority text check (priority in ('must', 'should', 'could', 'wont'));
alter table req_item add column release_id bigint references req_release;
alter table req_item add constraint req_item_planned_types check (
    type in ('business_requirement', 'functional_requirement', 'non_functional')
    or (priority is null and release_id is null));

create or replace view req_item_current as
    select distinct on (i.id) i.id, i.code, i.type, i.needs_review, i.review_reason,
           v.version, v.title, v.description, v.status, v.reason, v.created_at, i.module_id,
           i.priority, i.release_id
    from req_item i join req_item_version v on v.item_id = i.id
    order by i.id, v.version desc;

-- Releases join the change record.
alter table req_change_entry add column release_id bigint references req_release;
alter table req_change_entry drop constraint req_change_entry_entity_check;
alter table req_change_entry add constraint req_change_entry_entity_check
    check (entity in ('item', 'link', 'module', 'release'));
alter table req_change_entry drop constraint req_change_entry_check;
alter table req_change_entry add constraint req_change_entry_check
    check (num_nonnulls(item_id, link_id, module_id, release_id) = 1);

create function req_release_record() returns trigger language plpgsql as $$
declare
    change_field text;
    before_value text;
    after_value  text;
begin
    for change_field, before_value, after_value in
        values ('name', case when tg_op = 'UPDATE' then old.name end, new.name),
               ('position', case when tg_op = 'UPDATE' then old.position::text end, new.position::text)
    loop
        if before_value is distinct from after_value then
            insert into req_change_entry (change_id, entity, release_id, field, old_value, new_value)
            values (req_current_change(), 'release', new.id, change_field, before_value, after_value);
        end if;
    end loop;
    return null;
end
$$;

create trigger record_change after insert or update on req_release
    for each row execute function req_release_record();
create trigger keep_identity before update of code on req_release
    for each row when (old.code is distinct from new.code) execute function req_refuse();
create trigger keep before delete on req_release for each row execute function req_refuse();

create or replace function req_item_record() returns trigger language plpgsql as $$
begin
    perform req_record('item', new.id, null, null, 'module',
            (select code from module where id = old.module_id),
            (select code from module where id = new.module_id));
    perform req_record('item', new.id, null, null, 'priority', old.priority, new.priority);
    perform req_record('item', new.id, null, null, 'release',
            (select code from req_release where id = old.release_id),
            (select code from req_release where id = new.release_id));
    perform req_record('item', new.id, null, null, 'review_flag',
            case when old.needs_review then old.review_reason end,
            case when new.needs_review then new.review_reason end);
    return null;
end
$$;
