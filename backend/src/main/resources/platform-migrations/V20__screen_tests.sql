-- Screen scenarios and their test runs (docs/screens-design.md, step 6).
-- A test run belongs to a service or to a screen: exactly one of the two. Existing rows are all services.
-- No reference to adm_screen: a screen that was never deployed can still be deleted, and its runs stay as they were.
-- Adding and loosening columns does not touch the rows, so the keep triggers on adm_test_run do not fire.
alter table adm_test_run alter column service drop not null;
alter table adm_test_run add column screen text;
alter table adm_test_run add constraint adm_test_run_subject check (num_nonnulls(service, screen) = 1);
-- A run made on exactly the files of a deployed version names it, as for services (versions are never deleted).
alter table adm_test_run add constraint adm_test_run_screen_version
    foreign key (screen, version) references adm_screen_version;
create index adm_test_run_screen on adm_test_run (screen, id desc);

-- The draft's scenarios (adm_screen.scenarios: {"<name>": "<scenario as text>"}) join the change record, one entry per
-- scenario named tests/<name>.json, like the page.
create or replace function adm_screen_record() returns trigger language plpgsql as $$
begin
    if tg_op = 'INSERT' then
        perform adm_screen_record_entry(new.name, 'screen', null, 'created');
        perform adm_screen_record_entry(new.name, 'page.json', null, new.definition);
    elsif tg_op = 'UPDATE' then
        perform adm_screen_record_entry(new.name, 'page.json', old.definition, new.definition);
        perform adm_screen_record_entry(new.name, 'tests/' || k.key || '.json', old.scenarios ->> k.key,
                                        new.scenarios ->> k.key)
        from (select jsonb_object_keys(old.scenarios) as key union select jsonb_object_keys(new.scenarios)) k;
        perform adm_screen_record_entry(new.name, 'running version', old.live_version::text, new.live_version::text);
    else
        perform adm_screen_record_entry(old.name, 'screen', 'never deployed', null);
    end if;
    return null;
end
$$;

drop trigger record_change on adm_screen;
create trigger record_change after insert or delete or update of definition, scenarios, live_version on adm_screen
    for each row execute function adm_screen_record();
