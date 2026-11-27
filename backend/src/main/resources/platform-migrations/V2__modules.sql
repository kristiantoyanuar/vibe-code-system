-- Modules group requirements, two levels at most (the application enforces the depth).
create table module (
    id        bigserial primary key,
    code      text not null unique check (code ~ '^[A-Z][A-Z0-9-]{1,29}$' and code <> 'SHARED'),
    name      text not null,
    parent_id bigint references module
);

-- Not versioned: moving an item does not change what it says. Roles belong to no module.
alter table req_item add column module_id bigint references module;
alter table req_item add constraint req_item_role_has_no_module check (type <> 'role' or module_id is null);

create or replace view req_item_current as
    select distinct on (i.id) i.id, i.code, i.type, i.needs_review, i.review_reason,
           v.version, v.title, v.description, v.status, v.reason, v.created_at, i.module_id
    from req_item i join req_item_version v on v.item_id = i.id
    order by i.id, v.version desc;
