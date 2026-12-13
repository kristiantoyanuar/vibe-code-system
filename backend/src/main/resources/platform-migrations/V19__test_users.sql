-- Test users for screen previews and tests (docs/screens-design.md, step 5b). One per role, made by the platform,
-- never by a person. Not counted, not listed, never signed in with a password: the hash is "!", which no password matches.
alter table sec_user add column test_user boolean not null default false;
alter table sec_user add constraint sec_user_test_without_password check (not test_user or password_hash = '!');
