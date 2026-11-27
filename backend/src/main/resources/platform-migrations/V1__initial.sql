-- Design documents other than requirements. Versions are only ever added.
create table if not exists adm_definition (
    type        text not null check (type in ('data_model', 'bpmn')),
    name        text not null,
    version     integer not null,
    content     text not null,
    note        text not null,
    created_at  timestamptz not null default now(),
    primary key (type, name, version)
);

-- Requirements. req_item and req_link say what exists and what it connects;
-- their content is in the version tables, where rows are only ever added.
create table if not exists req_item (
    id            bigserial primary key,
    code          text not null unique,
    type          text not null check (type in ('business_requirement', 'functional_requirement',
                      'business_rule', 'acceptance_criterion', 'question', 'non_functional', 'role')),
    needs_review  boolean not null default false,
    review_reason text not null default '',
    unique (id, type)
);

create table if not exists req_item_version (
    item_id     bigint not null references req_item,
    version     integer not null,
    title       text not null,
    description text not null,
    status      text not null check (status in ('draft', 'agreed', 'dropped')),
    reason      text not null,
    created_at  timestamptz not null default now(),
    primary key (item_id, version)
);

create table if not exists req_relation_rule (
    relation  text not null,
    from_type text not null,
    to_type   text not null,
    primary key (relation, from_type, to_type)
);

insert into req_relation_rule (relation, from_type, to_type) values
    ('refines',    'functional_requirement', 'business_requirement'),
    ('constrains', 'business_rule',          'functional_requirement'),
    ('verifies',   'acceptance_criterion',   'functional_requirement'),
    ('blocks',     'question',               'business_requirement'),
    ('blocks',     'question',               'functional_requirement'),
    ('can',        'role',                   'functional_requirement'),
    ('cannot',     'role',                   'functional_requirement')
on conflict do nothing;

create table if not exists req_link (
    id            bigserial primary key,
    from_item     bigint not null,
    from_type     text not null,
    relation      text not null,
    to_item       bigint not null,
    to_type       text not null,
    needs_review  boolean not null default false,
    review_reason text not null default '',
    unique (from_item, relation, to_item),
    foreign key (from_item, from_type) references req_item (id, type),
    foreign key (to_item, to_type) references req_item (id, type),
    foreign key (relation, from_type, to_type) references req_relation_rule
);

create table if not exists req_link_version (
    link_id    bigint not null references req_link,
    version    integer not null,
    condition  text not null,
    status     text not null check (status in ('draft', 'agreed', 'dropped')),
    reason     text not null,
    created_at timestamptz not null default now(),
    primary key (link_id, version)
);

-- Last number used for each generated code, so codes are never reused.
create table if not exists req_code_counter (
    type        text primary key,
    last_number integer not null
);

create or replace view req_item_current as
    select distinct on (i.id) i.id, i.code, i.type, i.needs_review, i.review_reason,
           v.version, v.title, v.description, v.status, v.reason, v.created_at
    from req_item i join req_item_version v on v.item_id = i.id
    order by i.id, v.version desc;

create or replace view req_link_current as
    select distinct on (l.id) l.id, l.from_item, l.from_type, l.relation, l.to_item, l.to_type,
           l.needs_review, l.review_reason, v.version, v.condition, v.status, v.reason, v.created_at
    from req_link l join req_link_version v on v.link_id = l.id
    order by l.id, v.version desc;
