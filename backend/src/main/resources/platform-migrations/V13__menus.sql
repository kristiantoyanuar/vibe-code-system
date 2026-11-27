-- Menu entries of the main app. An entry names requirements: who sees it follows from the agreed 'can' links to
-- them, and where it sits follows from their module. Neither is stored here.
create table adm_menu (
    code     text primary key check (code ~ '^[a-z][a-z0-9-]{1,49}$'),
    title    text not null,
    position integer not null
);

create table adm_menu_requirement (
    menu    text not null references adm_menu on delete cascade,
    item_id bigint not null references req_item,
    primary key (menu, item_id)
);

-- Menus join the change record. An entry is named by text, because it can be removed and its history stays.
alter table req_change_entry add column menu text;
alter table req_change_entry drop constraint req_change_entry_entity_check;
alter table req_change_entry add constraint req_change_entry_entity_check
    check (entity in ('item', 'link', 'module', 'release', 'service', 'menu'));
alter table req_change_entry drop constraint req_change_entry_check;
alter table req_change_entry add constraint req_change_entry_check
    check (num_nonnulls(item_id, link_id, module_id, release_id, service, menu) = 1);

create index req_change_entry_menu on req_change_entry (menu);

create function adm_menu_record_entry(name text, field text, old_value text, new_value text) returns void
        language plpgsql as $$
begin
    if old_value is distinct from new_value then
        insert into req_change_entry (change_id, entity, menu, field, old_value, new_value)
        values (req_current_change(), 'menu', name, field, old_value, new_value);
    end if;
end
$$;

create function adm_menu_record() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        perform adm_menu_record_entry(old.code, 'menu', old.title, 'removed');
    else
        if tg_op = 'INSERT' then
            perform adm_menu_record_entry(new.code, 'menu', null, 'created');
        end if;
        perform adm_menu_record_entry(new.code, 'title', case when tg_op = 'UPDATE' then old.title end, new.title);
        perform adm_menu_record_entry(new.code, 'position',
                case when tg_op = 'UPDATE' then old.position::text end, new.position::text);
    end if;
    return null;
end
$$;

create trigger record_change after insert or update or delete on adm_menu
    for each row execute function adm_menu_record();
create trigger keep_identity before update of code on adm_menu
    for each row when (old.code is distinct from new.code) execute function req_refuse();

create function adm_menu_requirement_record() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        perform adm_menu_record_entry(old.menu, 'requirement', (select code from req_item where id = old.item_id), null);
    else
        perform adm_menu_record_entry(new.menu, 'requirement', null, (select code from req_item where id = new.item_id));
    end if;
    return null;
end
$$;

create trigger record_change after insert or delete on adm_menu_requirement
    for each row execute function adm_menu_requirement_record();
-- A requirement of an entry is added or removed, never changed, so that nothing goes unrecorded.
create trigger keep before update on adm_menu_requirement for each row execute function req_refuse();
