# A Git copy of what is built

**Status:** step 1 built, awaiting review.
**Date:** 28 November 2026

## Goal

Use ordinary Git (`log`, `diff`, `blame`, an editor's history view) on the application built in the box.

The database stays the master. Git is a copy that is only read: nothing in Git changes what runs.

## What is in the repository

```
services/journal/Journal.java        the Java files and README of the newest deployed version
services/journal/README.md
processes/journal-approval.bpmn      the newest saved version
migrations/0001_name.sql             one file per applied migration, never changed
```

Not included: service drafts (only what was deployed), requirements, menus, users and table data.

## One commit per publish

| Publish | In the commit |
| --- | --- |
| `service_deploy` | That service's folder becomes the new version |
| `process_save` | That process file is replaced |
| `migration_apply` | The new SQL file is added |
| `service_remove` of a deployed service | Its folder is removed |

The commit is dated when the publish happened. Its message:

```
service journal v3: <the note given at deploy>

Implements: FR-04, FR-05, RULE-07

Source: service journal 3
```

The last line says which publish it is. The codes are those named at publish time.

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

## Not now

Pushing to another server, branches, writing code through Git, requirements as files, a Git view in the admin app.

## Build steps

Each step is reviewed before the next.

| Step | Content | Done when |
| --- | --- | --- |
| 1 | `git` in the box, the volume, the application writes the repository from the database | A check builds a repository from sample versions with the right files, dates and messages |
| 2 | Run it after each publish and at startup, `/api/health`, nginx `/git/` | `git clone` on the Mac shows the past history, and a new deploy appears after `git pull` |
| 3 | Veridia HQ shows the clone address; docs updated | The address can be copied from the Services tab |
