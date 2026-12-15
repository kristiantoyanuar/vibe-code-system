create table req_experience_version (
    item_id bigint not null,
    version integer not null check (version > 0),
    based_on_requirement_version integer not null,
    status text not null check (status in ('draft', 'agreed')),
    experience jsonb not null check (jsonb_typeof(experience) = 'object'),
    reason text not null,
    created_at timestamptz not null default now(),
    primary key (item_id, version),
    foreign key (item_id, based_on_requirement_version) references req_item_version (item_id, version)
);

-- Carry forward each distinct legacy design with its original reason and timestamp.
-- Functional agreement alone cannot establish independent design approval.
with snapshots as (
    select v.*, lag(v.experience, 1, '{}'::jsonb) over (partition by v.item_id order by v.version) as previous
    from req_item_version v join req_item i on i.id = v.item_id
    where i.type = 'functional_requirement'
)
insert into req_experience_version (item_id, version, based_on_requirement_version, status, experience, reason, created_at)
select item_id, row_number() over (partition by item_id order by version), version, 'draft', experience, reason, created_at
from snapshots where experience is distinct from previous;

-- The original snapshots remain available in functional history. New design audit entries
-- come from design revisions, so later functional snapshots do not duplicate the audit.
create or replace function req_item_version_record() returns trigger language plpgsql as $$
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

create function req_experience_version_record() returns trigger language plpgsql as $$
declare
    previous req_experience_version;
    section text;
    field_change record;
begin
    select * into previous from req_experience_version where item_id = new.item_id order by version desc limit 1;
    perform req_record('item', new.item_id, null, null, 'experience.version', previous.version::text, new.version::text);
    perform req_record('item', new.item_id, null, null, 'experience.status', previous.status, new.status);
    foreach section in array array['ux', 'ui', 'design'] loop
        for field_change in
            select coalesce(before.key, after.key) as key, before.value as old_value, after.value as new_value
            from jsonb_each_text(previous.experience -> section) before
                 full join jsonb_each_text(new.experience -> section) after using (key)
            where before.value is distinct from after.value
            order by 1
        loop
            perform req_record('item', new.item_id, null, null, 'experience.' || section || '.' || field_change.key,
                    field_change.old_value, field_change.new_value);
        end loop;
    end loop;
    return new;
end
$$;

create trigger record_change before insert on req_experience_version
    for each row execute function req_experience_version_record();
create trigger keep before update or delete on req_experience_version
    for each row execute function req_refuse();
create trigger keep_all before truncate on req_experience_version
    execute function req_refuse();
