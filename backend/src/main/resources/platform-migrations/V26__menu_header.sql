-- A menu entry's place: the side menu, or the top bar, where its screen is shown on every page.
alter table adm_menu add column place text not null default 'side' check (place in ('side', 'header'));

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
        -- The usual place is not worth a line when an entry is made.
        if tg_op = 'UPDATE' then
            perform adm_menu_record_entry(new.code, 'place', old.place, new.place);
        elsif new.place <> 'side' then
            perform adm_menu_record_entry(new.code, 'place', null, new.place);
        end if;
    end if;
    return null;
end
$$;
