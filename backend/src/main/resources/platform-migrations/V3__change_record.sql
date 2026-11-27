-- Change record: every change to requirement data, with old and new value, reason and time.
-- Triggers write it, so no code path can forget to. Rows are only ever added.
-- The application gives the reason for the transaction in the setting app.change_reason.

create table req_change (
    id         bigserial primary key,
    reason     text not null,
    created_at timestamptz not null default now()
);

create table req_change_entry (
    id        bigserial primary key,
    change_id bigint not null references req_change,
    entity    text not null check (entity in ('item', 'link', 'module')),
    item_id   bigint references req_item,
    link_id   bigint references req_link,
    module_id bigint references module,
    field     text not null,
    old_value text,
    new_value text,
    check (num_nonnulls(item_id, link_id, module_id) = 1)
);

create index req_change_entry_change on req_change_entry (change_id);
create index req_change_entry_item on req_change_entry (item_id);
create index req_change_entry_link on req_change_entry (link_id);

alter table req_item_version add column change_id bigint references req_change;
alter table req_link_version add column change_id bigint references req_change;

-- Load what is already stored. Versions saved together share their time and reason.
-- A temporary column keeps each change's id equal to the order in which things happened.
insert into req_change (reason, created_at)
select reason, created_at
from (select reason, created_at from req_item_version
      union
      select reason, created_at from req_link_version) saved
order by created_at, reason;

update req_item_version v set change_id = c.id
from req_change c where c.reason = v.reason and c.created_at = v.created_at;

update req_link_version v set change_id = c.id
from req_change c where c.reason = v.reason and c.created_at = v.created_at;

alter table req_item_version alter column change_id set not null;
alter table req_link_version alter column change_id set not null;

insert into req_change_entry (change_id, entity, item_id, field, new_value)
select v.change_id, 'item', i.id, 'type', i.type
from req_item i join req_item_version v on v.item_id = i.id and v.version = 1
order by v.change_id, i.id;

insert into req_change_entry (change_id, entity, item_id, field, old_value, new_value)
select h.change_id, 'item', h.item_id, f.field, f.old_value, f.new_value
from (select *,
             lag(title) over w as old_title,
             lag(description) over w as old_description,
             lag(status) over w as old_status
      from req_item_version
      window w as (partition by item_id order by version)) h
cross join lateral (values
    (1, 'title', h.old_title, h.title),
    (2, 'description', h.old_description, h.description),
    (3, 'status', h.old_status, h.status)) f (position, field, old_value, new_value)
where f.old_value is distinct from f.new_value
order by h.change_id, h.item_id, f.position;

insert into req_change_entry (change_id, entity, link_id, field, old_value, new_value)
select h.change_id, 'link', h.link_id, f.field, f.old_value, f.new_value
from (select *,
             lag(condition) over w as old_condition,
             lag(status) over w as old_status
      from req_link_version
      window w as (partition by link_id order by version)) h
cross join lateral (values
    (1, 'condition', h.old_condition, nullif(h.condition, '')),
    (2, 'status', h.old_status, h.status)) f (position, field, old_value, new_value)
where nullif(f.old_value, '') is distinct from f.new_value
order by h.change_id, h.link_id, f.position;

-- Modules and review flags had no history. Record how they stand now as a starting point.
do $$
declare
    baseline bigint;
begin
    if exists (select 1 from module) or exists (select 1 from req_item) then
        insert into req_change (reason)
        values ('Starting point when change recording began; earlier module and review flag changes are unknown')
        returning id into baseline;

        insert into req_change_entry (change_id, entity, module_id, field, new_value)
        select baseline, 'module', m.id, f.field, f.value
        from module m
        left join module p on p.id = m.parent_id
        cross join lateral (values ('name', m.name), ('parent', p.code)) f (field, value)
        where f.value is not null
        order by m.id;

        insert into req_change_entry (change_id, entity, item_id, field, new_value)
        select baseline, 'item', i.id, 'module', m.code
        from req_item i join module m on m.id = i.module_id
        order by i.id;

        insert into req_change_entry (change_id, entity, item_id, field, new_value)
        select baseline, 'item', id, 'review_flag', review_reason from req_item where needs_review order by id;

        insert into req_change_entry (change_id, entity, link_id, field, new_value)
        select baseline, 'link', id, 'review_flag', review_reason from req_link where needs_review order by id;
    end if;
end
$$;

-- The change of the current transaction, created when the first thing is recorded, so none is empty.
create function req_current_change() returns bigint language plpgsql as $$
declare
    change bigint := nullif(current_setting('app.change_id', true), '')::bigint;
begin
    if change is null then
        insert into req_change (reason)
        values (coalesce(nullif(current_setting('app.change_reason', true), ''), 'direct database edit'))
        returning id into change;
        perform set_config('app.change_id', change::text, true);
    end if;
    return change;
end
$$;

create function req_record(entity text, item bigint, link bigint, module bigint,
        field text, old_value text, new_value text) returns void language plpgsql as $$
begin
    if old_value is distinct from new_value then
        insert into req_change_entry (change_id, entity, item_id, link_id, module_id, field, old_value, new_value)
        values (req_current_change(), entity, item, link, module, field, old_value, new_value);
    end if;
end
$$;

create function req_item_version_record() returns trigger language plpgsql as $$
declare
    previous req_item_version;
begin
    new.change_id := req_current_change();
    select * into previous from req_item_version where item_id = new.item_id order by version desc limit 1;
    if previous.item_id is null then
        perform req_record('item', new.item_id, null, null, 'type', null,
                (select type from req_item where id = new.item_id));
    end if;
    perform req_record('item', new.item_id, null, null, 'title', previous.title, new.title);
    perform req_record('item', new.item_id, null, null, 'description', previous.description, new.description);
    perform req_record('item', new.item_id, null, null, 'status', previous.status, new.status);
    return new;
end
$$;

create trigger record_change before insert on req_item_version
    for each row execute function req_item_version_record();

create function req_link_version_record() returns trigger language plpgsql as $$
declare
    previous req_link_version;
begin
    new.change_id := req_current_change();
    select * into previous from req_link_version where link_id = new.link_id order by version desc limit 1;
    perform req_record('link', null, new.link_id, null, 'condition',
            nullif(previous.condition, ''), nullif(new.condition, ''));
    perform req_record('link', null, new.link_id, null, 'status', previous.status, new.status);
    return new;
end
$$;

create trigger record_change before insert on req_link_version
    for each row execute function req_link_version_record();

-- Module of an item and review flags. A flag's value is its reason; no value means not flagged.
create function req_item_record() returns trigger language plpgsql as $$
begin
    perform req_record('item', new.id, null, null, 'module',
            (select code from module where id = old.module_id),
            (select code from module where id = new.module_id));
    perform req_record('item', new.id, null, null, 'review_flag',
            case when old.needs_review then old.review_reason end,
            case when new.needs_review then new.review_reason end);
    return null;
end
$$;

create trigger record_change after update on req_item
    for each row execute function req_item_record();

create function req_link_record() returns trigger language plpgsql as $$
begin
    perform req_record('link', null, new.id, null, 'review_flag',
            case when old.needs_review then old.review_reason end,
            case when new.needs_review then new.review_reason end);
    return null;
end
$$;

create trigger record_change after update on req_link
    for each row execute function req_link_record();

create function req_module_record() returns trigger language plpgsql as $$
begin
    -- old is all nulls on insert.
    perform req_record('module', null, null, new.id, 'name',
            case when tg_op = 'UPDATE' then old.name end, new.name);
    perform req_record('module', null, null, new.id, 'parent',
            case when tg_op = 'UPDATE' then (select code from module where id = old.parent_id) end,
            (select code from module where id = new.parent_id));
    return null;
end
$$;

create trigger record_change after insert or update on module
    for each row execute function req_module_record();

-- History is never edited or removed. What it describes cannot be renamed, so old entries stay readable.
create function req_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'the change record cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep before update or delete on req_change for each row execute function req_refuse();
create trigger keep before update or delete on req_change_entry for each row execute function req_refuse();
create trigger keep before update or delete on req_item_version for each row execute function req_refuse();
create trigger keep before update or delete on req_link_version for each row execute function req_refuse();
create trigger keep_all before truncate on req_change execute function req_refuse();
create trigger keep_all before truncate on req_change_entry execute function req_refuse();
create trigger keep_all before truncate on req_item_version execute function req_refuse();
create trigger keep_all before truncate on req_link_version execute function req_refuse();

create trigger keep_identity before update of code, type on req_item
    for each row when (old.code is distinct from new.code or old.type is distinct from new.type)
    execute function req_refuse();
create trigger keep_identity before update of from_item, relation, to_item on req_link
    for each row when (old.from_item is distinct from new.from_item or old.relation is distinct from new.relation
        or old.to_item is distinct from new.to_item)
    execute function req_refuse();
create trigger keep_identity before update of code on module
    for each row when (old.code is distinct from new.code) execute function req_refuse();
create trigger keep before delete on req_item for each row execute function req_refuse();
create trigger keep before delete on req_link for each row execute function req_refuse();
create trigger keep before delete on module for each row execute function req_refuse();
