-- Which requirements were implemented by what was built. A link names a requirement as it read then (its version)
-- and one version of an artifact: a database migration, a process or a service. Links and completion marks are never
-- edited or deleted, only marked removed. Both appear in the requirement's change record.
create table adm_implementation (
    id               bigserial primary key,
    item_id          bigint not null references req_item,
    item_version     integer not null,
    kind             text not null check (kind in ('migration', 'process', 'service')),
    artifact         text not null,
    artifact_version integer not null,
    note             text not null,
    created_at       timestamptz not null default now(),
    removed_at       timestamptz,
    removed_note     text
);
create unique index adm_implementation_active on adm_implementation (item_id, kind, artifact, artifact_version)
    where removed_at is null;

-- The user's word that a requirement is finished.
create table adm_completion (
    id           bigserial primary key,
    item_id      bigint not null references req_item,
    item_version integer not null,
    note         text not null,
    created_at   timestamptz not null default now(),
    removed_at   timestamptz,
    removed_note text
);
create unique index adm_completion_active on adm_completion (item_id) where removed_at is null;

create function adm_implementation_record() returns trigger language plpgsql as $$
declare
    what text := new.kind || ' ' || new.artifact || ' ' ||
        case when new.kind = 'migration' then '(number ' || new.artifact_version || ')'
             else 'version ' || new.artifact_version end;
begin
    perform req_record('item', new.item_id, null, null, 'implemented by',
            case when tg_op = 'UPDATE' then what end, case when tg_op = 'INSERT' then what end);
    return null;
end
$$;

create function adm_completion_record() returns trigger language plpgsql as $$
begin
    perform req_record('item', new.item_id, null, null, 'complete',
            case when tg_op = 'UPDATE' then 'complete at version ' || new.item_version end,
            case when tg_op = 'INSERT' then 'complete at version ' || new.item_version end);
    return null;
end
$$;

create trigger record_change after insert or update on adm_implementation
    for each row execute function adm_implementation_record();
create trigger record_change after insert or update on adm_completion
    for each row execute function adm_completion_record();

-- Only "removed" may be set, and only once.
create function adm_only_remove() returns trigger language plpgsql as $$
begin
    if tg_op <> 'UPDATE' or old.removed_at is not null or new.removed_at is null
            or to_jsonb(old) - 'removed_at' - 'removed_note' <> to_jsonb(new) - 'removed_at' - 'removed_note' then
        raise exception 'links and completion marks are only added or marked removed (% on %)', tg_op, tg_table_name;
    end if;
    return new;
end
$$;

create trigger keep before update or delete on adm_implementation for each row execute function adm_only_remove();
create trigger keep before update or delete on adm_completion for each row execute function adm_only_remove();
create trigger keep_all before truncate on adm_implementation execute function req_refuse();
create trigger keep_all before truncate on adm_completion execute function req_refuse();

-- Active links. 'current': what it names is still in use (a migration always; the newest process version; the
-- running service version). 'outdated': the requirement's title or description has changed since.
create view adm_implementation_current as
    select l.id, i.code, i.title, i.type, l.item_id, l.kind, l.artifact, l.artifact_version, l.note,
           l.created_at,
           case l.kind
               when 'migration' then true
               when 'process' then l.artifact_version = (select max(d.version) from adm_definition d
                                                          where d.type = 'bpmn' and d.name = l.artifact)
               else l.artifact_version is not distinct from
                    (select s.live_version from adm_service s where s.name = l.artifact)
           end as current,
           (v.title, v.description) is distinct from (i.title, i.description) as outdated
    from adm_implementation l
    join req_item_current i on i.id = l.item_id
    join req_item_version v on v.item_id = l.item_id and v.version = l.item_version
    where l.removed_at is null;

-- Progress of everything that can be built. Linked is not finished: only the user's mark makes it complete.
create view adm_progress as
    select i.id as item_id, i.code, i.type, i.title,
           case
               when c.item_id is not null and not c.outdated and l.fresh > 0 then 'complete'
               when c.item_id is not null or (l.used > 0 and l.fresh = 0) then 'outdated'
               when l.used > 0 then 'in progress'
               else 'not started'
           end as progress,
           l.used as links
    from req_item_current i
    left join (select m.item_id, (v.title, v.description) is distinct from (n.title, n.description) as outdated
               from adm_completion m
               join req_item_current n on n.id = m.item_id
               join req_item_version v on v.item_id = m.item_id and v.version = m.item_version
               where m.removed_at is null) c on c.item_id = i.id
    cross join lateral (select count(*) filter (where a.current) as used,
                               count(*) filter (where a.current and not a.outdated) as fresh
                        from adm_implementation_current a where a.item_id = i.id) l
    where i.type <> 'role' and i.status <> 'dropped';

-- DatabaseSetup gives the application the new tables; these may not be deleted from.
revoke delete on adm_implementation, adm_completion from app_runtime;
