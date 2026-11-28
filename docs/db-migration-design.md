# Data model and database migrations: design

27 November 2026. **Built and installed in the box.** See section 7. Backups from before: `backups/*-before-db-tools.sql`, image `super-engineer-box:before-db-tools`.

Decided by the user: migrations are sent through MCP tools to the running box, without a rebuild. A separate
session builds the General Ledger and uses these tools.

## 1. The main idea

- The **data model** is the tables themselves, drawn in the admin app.
- A **migration** is the SQL that changes the real tables. The building session writes it.
- The box tries it, applies it and remembers it. A migration is never edited. A mistake is fixed by the next one.

**Changed later on 27 November 2026:** the data model document feature was removed. The real tables are the data
model. `migration_apply` takes no data model version (`V8__no_data_model.sql`). Sections below say how it was first
designed.

## 2. Tools

| Tool | Does | Changes data |
| --- | --- | --- |
| `db_schema` | Shows the application's real tables: columns, constraints, indexes, triggers, row counts | No |
| `migration_list` | Applied migrations: number, name, note, time. One can be read with its SQL | No |
| `migration_check` | Runs the SQL, reports what would change or the error, then undoes everything | No |
| `migration_apply` | Runs the SQL and records it, in one transaction. Claude shows it and asks you first | Yes |

`migration_apply` needs: a name, the SQL and a note saying why.

`migration_check` reports tables and columns added, changed and removed, and changes in row counts. Anything
that loses data is listed first.

If any statement fails, nothing is changed and nothing is recorded.

## 3. Where things live

| What | Where |
| --- | --- |
| Application tables | Their own database schema, `app` |
| Platform and engine tables | `public`, as now |
| Migration record | Platform table `adm_migration`. Rows cannot be changed or deleted |

## 4. Safety

Today the application logs in to PostgreSQL as a superuser. SQL sent through a tool must never run that way.

| Login | Used by | May do |
| --- | --- | --- |
| `platform` (superuser, as now) | Platform migrations at startup only | Everything |
| `app_builder` | `migration_check` and `migration_apply` | Create and change things in `app` only |
| `app_runtime` | The running application | Read and write rows in platform, engine and `app` tables. Not a superuser |

- `app_builder` uses its own connection. It is not a role switch, which the SQL could undo.
- A migration may not contain `commit` or `rollback`, otherwise a check could keep its changes. How to enforce
  this must be tested.
- A time limit applies to running and to waiting for a lock.

**A risk that remains.** A migration may create triggers (needed to protect posted journals, RULE-05). A trigger
runs with the rights of whoever writes the row, which is `app_runtime`. A badly written or hostile trigger could
therefore change platform rows that the application itself may change. It could not run commands in the box.
Your review of the SQL before it is applied is the protection.

## 5. Not included

- No SQL generated from a written design.
- No automatic backup. Before a migration that loses data, take a `pg_dump` into `backups/`.
- No undo. Write a new migration.
- No loading of migrations into a new empty box. Needed later. Until then the database backup is the only copy.
- Migrations and Java code can get out of step. The application does not detect this.

## 6. Build steps

You review after each one.

| Step | Built | Your check |
| --- | --- | --- |
| 1 | Schema `app` and the limited logins | Application works as before; `app_builder` cannot read requirements |
| 2 | `db_schema`, `migration_list` | They show an empty application |
| 3 | `migration_check` | Good SQL is reported, bad or forbidden SQL is refused, nothing stays |
| 4 | `migration_apply` | A table appears, is recorded, and survives a restart |

Tests run in `box/check.sh` against a throwaway database.

## 7. As built

All four steps were built together at the user's request.

- Logins are set up by `DatabaseSetup.java` on every start, before anything connects. The migration record is
  `V7__migration_record.sql`. Migrations run in `Migrations.java`.
- SQL runs inside the function `public.run_migration`. PostgreSQL refuses commit, rollback and savepoints inside a
  function, also through `do` blocks and procedures.
- `app_runtime` owns the engine's tables and may create objects in `public`, because the engine upgrades its own
  tables. It does not own platform tables, so it cannot truncate them or disable their triggers.
- `app_builder` can also add rows to `adm_migration`, so that SQL and record are saved together. A migration could
  therefore add a false row. It cannot change or delete one.
- Triggers that a migration puts on `app` tables run as `app_runtime`, as described in section 4.
- `dataLoss` does not see values overwritten by an `update`.
- Statement limit 30 seconds, lock wait 5 seconds.
- Restoring a database dump into a **new** box: start the box once first, so the logins exist.
- The admin app's **Data model** tab has two views of the real tables: **Diagram** (ERD) and **Tables** (a list,
  and each table's columns, constraints, indexes and triggers, in `Tables.tsx`). Neither shows row data.
- The ERD is drawn from the real tables
  (`DataModel.tsx`, `Erd.tsx`, layout in `erdLayout.ts`), with the
  relationships in words. A box shows only the table's name unless "Show columns" is ticked. The diagram can be
  zoomed, scrolls in its own frame and can be dragged with the mouse.

Tests: `DatabaseCheck.java` in `box/check.sh`. Also rehearsed on a copy of the real database: upgrade, data
unchanged, ordinary saves still work, restart, and the previous image still starts on the upgraded database.
