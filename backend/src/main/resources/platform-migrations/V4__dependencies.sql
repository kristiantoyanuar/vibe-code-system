-- "A depends_on B": A cannot work without B. Same level only. The application also refuses cycles.
insert into req_relation_rule (relation, from_type, to_type) values
    ('depends_on', 'functional_requirement', 'functional_requirement'),
    ('depends_on', 'business_requirement',   'business_requirement');

alter table req_link add constraint req_link_no_self_dependency
    check (relation <> 'depends_on' or from_item <> to_item);
