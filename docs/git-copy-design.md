# A Git copy of what is built

**Status:** steps 1 to 3 built, awaiting review. Screens added 13 December 2026 (`screens-design.md`, step 4).
**Date:** 28 November 2026

## Goal

Use ordinary Git (`log`, `diff`, `blame`, an editor's history view) on the application built in the box.

The database stays the master. Git is a copy that is only read: nothing in Git changes what runs.

## What is in the repository

```
services/journal/Journal.java        the Java files and README of the newest deployed version
services/journal/README.md
screens/journal-detail/page.json     the newest deployed version of a screen's page
screens/journal-detail/tests/<name>.json   its stored scenarios, one file each (`screen_scenario_save`, versioned with the page; built in step 6)
processes/journal-approval.bpmn      the newest saved version
migrations/0001_name.sql             one file per applied migration, never changed
```

Not included: service and screen drafts (only what was deployed), requirements, menus (so the link from an entry to a
screen is not recorded either), users and table data.

## One commit per publish

| Publish | In the commit |
| --- | --- |
| `service_deploy` | That service's folder becomes the new version |
| `process_save` | That process file is replaced |
| `migration_apply` | The new SQL file is added |
| `service_remove` of a deployed service | Its folder is removed |
| `screen_deploy` | That screen's folder becomes the new version |
| `screen_remove` of a deployed screen | Its folder is removed |

The commit is dated when the publish happened. Its message:

```
service journal v3: <the note given at deploy>

Implements: FR-04, FR-05, RULE-07

Source: service journal 3
```

A screen's commit reads `screen journal-detail v2: <note>`, with the last line `Source: screen journal-detail 2`; a
removal's source is `screen-removal <name> <change entry>`. The last line says which publish it is. The codes are those named at publish time.

The author is always "Super Engineer": who made a change is not recorded.

## Past history

The database already keeps every deployed service version, saved process version and migration, with date and note.
The first run turns them into commits in date order, so the repository starts with the whole history.

## How it is made

- A bare repository in a new Docker volume, written by the main application with the `git` program (added to the
  box image).
- After each publish, and at startup, the application adds the commits that are missing. It reads what is already
  there from the repository itself, so no new database table is needed.
- A failure never fails the publish. It is shown in `/api/health` and tried again at the next publish or startup.
- Commits are only added. A requirement linked to a version later (`implementation_link`) does not change an old
  message.
- The volume needs no backup: if lost, it is rebuilt from the database. A rebuilt repository can have different
  commit ids, so clone it again.

## Reading it

```
git clone http://127.0.0.1:8400/git/app.git
git pull
```

Read only, and only from this machine, like the admin app. nginx serves the files; pushing is refused.

## The Git tab in Veridia HQ

Read only, from the same repository, through the platform API (`GET /api/git/commits` and `/api/git/commits/<id>`; the
history shows the newest 1000).

- **History:** commits newest first, with date, note and requirement codes. Filter by service, screen, process or requirement
  code (the list of what was published is built from the commits, so a screen appears as `screen <name>`). A commit shows its changed files with added and removed lines.
- **Files:** the folders as of any commit; a file's content and its own history.
- **Blame:** for each line of a file, the publish that last changed it.

## Not now

Pushing to another server, branches, writing code through Git, requirements as files.

## Build steps

Each step is reviewed before the next.

| Step | Content | Done when |
| --- | --- | --- |
| 1 | `git` in the box, the volume, the application writes the repository from the database | A check builds a repository from sample versions with the right files, dates and messages |
| 2 | Run it after each publish and at startup, `/api/health`, nginx `/git/` | `git clone` on the Mac shows the past history, and a new deploy appears after `git pull` |
| 3 | Git tab in Veridia HQ: history and diffs, with the clone address; docs updated | A commit's changed lines can be read, filtered by service, process or requirement code |
| 4 | Git tab: file browser and blame | A file can be opened as of any commit, with the publish that last changed each line |
