-- Processes run on their saved BPMN version, so a saved version can never be changed or removed.
create function adm_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'saved process versions cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep_process_update before update on adm_definition
    for each row when (old.type = 'bpmn' or new.type = 'bpmn') execute function adm_refuse();
create trigger keep_process_delete before delete on adm_definition
    for each row when (old.type = 'bpmn') execute function adm_refuse();
create trigger keep_all before truncate on adm_definition execute function adm_refuse();
