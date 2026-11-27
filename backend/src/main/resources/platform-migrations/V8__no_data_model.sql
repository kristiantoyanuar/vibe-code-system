-- The data model document is no longer a feature: the application's real tables are the data model.
-- Documents saved before stay in adm_definition, but nothing reads them.
alter table adm_migration drop column data_model, drop column data_model_version;
