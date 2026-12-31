# Database passwords (finding S3)

Design, 31 December 2026, approved (A, B, C; native installs first). Steps A, B and C are built for native
installs; the Docker box still has a superuser `platform` and no passwords. See `security-baseline.md`.

## Today

`pg_hba.conf` accepts `platform` (a superuser), `app_runtime` and `app_builder` from `127.0.0.1` with no password. So
**any program or shell user on the machine can become the database superuser**, and a superuser can run operating
system commands as `postgres`. That includes the MCP server, the browser add-on (Chromium) and, where the SSH tools
point at the box itself, the user they log in as, whatever rights that user was meant to have.

On Alpine the rules that PostgreSQL ships for local (socket) logins may also be `trust`.

## Goal

1. A program on the box that is not the main app cannot log in to the database without a password it cannot read.
2. Even the main app's logins cannot run operating system commands.

**Not a goal, because passwords cannot give it:** keeping service code out. A service runs inside the main app and can
read whatever the app can. Deploying a service stays equal to owning the application and its data.

## Step A: each program its own system user

The main app, the MCP server and the screen runner all run as `superengineer`. A process can read another's
environment when both have the same user, so a password given to the app would be readable by the other two.

- Native: users `superengineer` (app), `se-mcp`, `se-browser`. Check which files the other two need.
- Docker (later): the MCP server gets a user other than `nobody`.

## Step B: passwords

- The installer makes three random passwords on first use and keeps them in `/etc/super-engineer/db.env`, owner
  `root`, mode 600. systemd and OpenRC read it as root and pass it to the main app's service only.
- The installer sets `platform`'s password as `postgres`. `DatabaseSetup` sets those of `app_runtime` and
  `app_builder` at each start (it already creates both).
- `application.properties`: `spring.datasource.password=${DB_RUNTIME_PASSWORD:}` and the same for the other two.
  `Migrations` uses the builder's password instead of `""`. Export and import already pass `PGPASSWORD`.
- Programs the app starts (screen build, `ssh`, `pg_dump`) get only the variables they need.
- The `pg_hba.conf` block covers every login, so no rule below it applies:

```
local all postgres peer
local all all      scram-sha-256
host  all all 127.0.0.1/32 scram-sha-256
host  all all ::1/128      scram-sha-256
```

The same four for `replication`, which `all` does not cover: the shipped rules for it could be `trust`.

`su postgres -c psql` and the backup before an upgrade keep working. A login made by hand keeps working if it has a
password.

**Order in the installer:** stop the services, set the passwords, write the block, reload PostgreSQL, start. Today the
block is written while the old app still runs, which would cut it off during the build.

**Going back:** installing the earlier release writes its own block again. No data changes.

## Step C: `platform` stops being a superuser

`box/db-roles.sql`, run as `postgres` by the installer: `platform` is `NOSUPERUSER CREATEDB CREATEROLE` and a member of
`app_runtime` and `app_builder` with the right to manage them (`CREATEROLE` reaches only roles it was given that right
on). It keeps owning the database, so imports and migrations work as before.

One change was needed: an import now grants `app_runtime` its right to schema `public` in the staged database before
`pg_restore`, which gives it tables first.

A platform migration that needs a superuser would now fail at start: `box/check.sh` runs every database check with
the same roles, so it fails there first.

## Developer machine and checks

A developer's Docker box works as before. `box/check.sh` sets every throwaway database up with `box/db-roles.sql`, and
one more run (`PasswordCheck`) asks for passwords.

Docker (not built): passwords are made at the first start and kept in a volume; `start.sh` rewrites `pg_hba.conf` for data made
before this.

## Order

A, B, C, each built, checked and reviewed before the next. A and B close the open door; C limits the damage.
