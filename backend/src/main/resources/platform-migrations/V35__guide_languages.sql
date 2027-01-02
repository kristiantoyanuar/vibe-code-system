-- The user guide in more than one language. A page keeps one code; each language has its own title, text and versions.
-- The main language carries what is true of the page (module, order, requirements). A translation records the version
-- of the main language it was made from, so that a later change of that text shows it as behind.

create table adm_doc_language (
    code text primary key check (code ~ '^[a-z]{2}$'),
    name text not null,
    main boolean not null default false,
    position integer not null unique
);
create unique index adm_doc_language_main on adm_doc_language (main) where main;
insert into adm_doc_language (code, name, main, position) values ('en', 'English', true, 1), ('id', 'Bahasa Indonesia', false, 2);

-- The pages written so far are English. The default only labels them.
alter table adm_doc_page_version add column language text not null default 'en' references adm_doc_language;
alter table adm_doc_page_version alter column language drop default;
alter table adm_doc_page_version add column source_version integer check (source_version > 0);
alter table adm_doc_page_version drop constraint adm_doc_page_version_pkey;
alter table adm_doc_page_version add primary key (page, language, version);

create or replace function adm_doc_version_record() returns trigger language plpgsql as $$
declare
    previous adm_doc_page_version;
begin
    select * into previous from adm_doc_page_version where page = new.page and language = new.language
            order by version desc limit 1;
    if (select main from adm_doc_language where code = new.language) then
        perform adm_doc_record_entry(new.page, 'title', previous.title, new.title);
        perform adm_doc_record_entry(new.page, 'module', (select code from module where id = previous.module_id),
                (select code from module where id = new.module_id));
        perform adm_doc_record_entry(new.page, 'page.md', previous.body, new.body);
        perform adm_doc_record_entry(new.page, 'requirements', previous.requirements::text, new.requirements::text);
    else
        perform adm_doc_record_entry(new.page, 'title (' || new.language || ')', previous.title, new.title);
        perform adm_doc_record_entry(new.page, 'page.' || new.language || '.md', previous.body, new.body);
        perform adm_doc_record_entry(new.page, 'translated from (' || new.language || ')',
                previous.source_version::text, new.source_version::text);
    end if;
    return new;
end
$$;
