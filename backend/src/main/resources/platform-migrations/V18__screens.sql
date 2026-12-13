-- Screens: pages described as data (docs/screens-design.md). A draft is edited; a deployed version is kept as it was.
create table adm_screen (
    name         text primary key check (name ~ '^[a-z][a-z0-9-]{1,49}$'),
    definition   text not null,
    scenarios    jsonb not null default '{}',
    live_version integer,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now()
);

create table adm_screen_version (
    screen               text not null references adm_screen,
    version              integer not null,
    definition           text not null,
    scenarios            jsonb not null default '{}',
    note                 text not null,
    requirements         jsonb not null,
    gate_run_id          bigint references adm_test_run,
    tests_skipped_reason text check (tests_skipped_reason is null or length(btrim(tests_skipped_reason)) > 0),
    files_hash           text not null,
    created_at           timestamptz not null default now(),
    primary key (screen, version)
);

create function adm_screen_version_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'deployed screen versions cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep_screen_version before update or delete on adm_screen_version
    for each row execute function adm_screen_version_refuse();
create trigger keep_all_screen_versions before truncate on adm_screen_version
    execute function adm_screen_version_refuse();

revoke update, delete on adm_screen_version from app_runtime;

-- A menu entry may open a screen, by name. No reference: a screen can be removed and the entry stays.
alter table adm_menu add column screen text check (screen ~ '^[a-z][a-z0-9-]{1,49}$');

-- Screens join the change record, named by text like services and menus.
alter table req_change_entry add column screen text;
alter table req_change_entry drop constraint req_change_entry_entity_check;
alter table req_change_entry add constraint req_change_entry_entity_check
    check (entity in ('item', 'link', 'module', 'release', 'service', 'menu', 'screen'));
alter table req_change_entry drop constraint req_change_entry_check;
alter table req_change_entry add constraint req_change_entry_check
    check (num_nonnulls(item_id, link_id, module_id, release_id, service, menu, screen) = 1);

create index req_change_entry_screen on req_change_entry (screen);

create function adm_screen_record_entry(name text, field text, old_value text, new_value text) returns void
        language plpgsql as $$
begin
    if old_value is distinct from new_value then
        insert into req_change_entry (change_id, entity, screen, field, old_value, new_value)
        values (req_current_change(), 'screen', name, field, old_value, new_value);
    end if;
end
$$;

-- Creation, the draft's page as it was and as it became, which version runs, and deletion.
create function adm_screen_record() returns trigger language plpgsql as $$
begin
    if tg_op = 'INSERT' then
        perform adm_screen_record_entry(new.name, 'screen', null, 'created');
        perform adm_screen_record_entry(new.name, 'page.json', null, new.definition);
    elsif tg_op = 'UPDATE' then
        perform adm_screen_record_entry(new.name, 'page.json', old.definition, new.definition);
        perform adm_screen_record_entry(new.name, 'running version', old.live_version::text, new.live_version::text);
    else
        perform adm_screen_record_entry(old.name, 'screen', 'never deployed', null);
    end if;
    return null;
end
$$;

create trigger record_change after insert or delete or update of definition, live_version on adm_screen
    for each row execute function adm_screen_record();

-- The menu entry's screen is recorded with its other fields.
create or replace function adm_menu_record() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        perform adm_menu_record_entry(old.code, 'menu', old.title, 'removed');
    else
        if tg_op = 'INSERT' then
            perform adm_menu_record_entry(new.code, 'menu', null, 'created');
        end if;
        perform adm_menu_record_entry(new.code, 'title', case when tg_op = 'UPDATE' then old.title end, new.title);
        perform adm_menu_record_entry(new.code, 'section', case when tg_op = 'UPDATE' then old.section end,
                new.section);
        perform adm_menu_record_entry(new.code, 'screen', case when tg_op = 'UPDATE' then old.screen end,
                new.screen);
        perform adm_menu_record_entry(new.code, 'position',
                case when tg_op = 'UPDATE' then old.position::text end, new.position::text);
    end if;
    return null;
end
$$;

-- A screen version can implement a requirement, like a service version.
alter table adm_implementation drop constraint adm_implementation_kind_check;
alter table adm_implementation add constraint adm_implementation_kind_check
    check (kind in ('migration', 'process', 'service', 'screen'));

create or replace view adm_implementation_current as
    select l.id, i.code, i.title, i.type, l.item_id, l.kind, l.artifact, l.artifact_version, l.note,
           l.created_at,
           case l.kind
               when 'migration' then true
               when 'process' then l.artifact_version = (select max(d.version) from adm_definition d
                                                          where d.type = 'bpmn' and d.name = l.artifact)
               when 'screen' then l.artifact_version is not distinct from
                    (select s.live_version from adm_screen s where s.name = l.artifact)
               else l.artifact_version is not distinct from
                    (select s.live_version from adm_service s where s.name = l.artifact)
           end as current,
           (v.title, v.description) is distinct from (i.title, i.description) as outdated
    from adm_implementation l
    join req_item_current i on i.id = l.item_id
    join req_item_version v on v.item_id = l.item_id and v.version = l.item_version
    where l.removed_at is null;
