-- A menu entry may name a section: a heading inside its module's group.
alter table adm_menu add column section text check (length(section) between 1 and 40);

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
        perform adm_menu_record_entry(new.code, 'position',
                case when tg_op = 'UPDATE' then old.position::text end, new.position::text);
    end if;
    return null;
end
$$;
