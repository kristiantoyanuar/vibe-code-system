alter table req_item_version add column experience jsonb not null default '{}'::jsonb
    check (jsonb_typeof(experience) = 'object');

create or replace view req_item_current as
    select distinct on (i.id) i.id, i.code, i.type, i.needs_review, i.review_reason,
           v.version, v.title, v.description, v.status, v.reason, v.created_at, i.module_id,
           i.priority, i.release_id, v.experience::text as experience
    from req_item i join req_item_version v on v.item_id = i.id
    order by i.id, v.version desc;

create or replace function req_item_version_record() returns trigger language plpgsql as $$
declare
    previous req_item_version;
    section text;
    field_change record;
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
