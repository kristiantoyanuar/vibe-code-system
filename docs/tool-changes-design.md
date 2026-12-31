# Changes to existing MCP tools

31 December 2026. **Proposal. Nothing is built.**

## Why

Adding Indonesian and English to an application built in the box showed two limits.

1. A React screen's settings (`apis`, `opens`, `title`, `params`) can only be changed with `screen_save`, which needs
   every file again. Adding one route to about 55 screens means resending 55 whole projects. `screen_get` also returns
   every file, so reading costs as much.
2. The header belongs to the host app, so no tool can put a language switch in it.

`screen_file_save` already adds, replaces or removes one file. Editing the code of one file is not a problem.

## Decisions

- Extend existing tools. No new tools.
- A call that works today gives the same result after the change.
- The header gets a place for the application's own screens. The side menu, sign-in page and product name stay built in.

## Step 1: cheaper screen edits

### `screen_save`: leaving out `files` keeps them

For an existing React draft, a definition with `kind: "react"` and no `files` key takes the draft's files. The merged
definition is then checked and saved as now.

- The other settings are still replaced as a whole. Leaving out `apis` still means the screen has none.
- `files: {}` is still refused.
- A new screen, or a screen that is not yet React, still needs its files. Today's error stays.

### `screen_file_save`: several files in one call

A new input `files`, a map of path to content, where `null` removes the file. Give either `path` (with or without
`content`) or `files`, not both. `name` and `reason` stay required; `path` is no longer required by the schema.

All changes are applied to the draft and checked once. If the result is refused, nothing is saved.

### `screen_get`: read less

| Input | Answer |
| --- | --- |
| neither | As now |
| `files: false` | The settings without `definition.files`, plus `fileNames` with each file's size |
| `path` | As `files: false`, plus that one file's content |

Both work with `version`. `path` for a file that does not exist, or for a screen that is not React, is refused.

An answer with `files: false` can be edited and sent back to `screen_save`, which keeps the files.

### Changes

- `mcp-server-rs/reference/tools.json`: the inputs and descriptions.
- `mcp-server-rs/src/tools.rs`: pass `files` on, and `path` and `files` as query parameters of `screen_get`.
- `ScreenController.java`: `get`, `save`, `saveFile` and the `ProjectFile` record.
- `ScreenCheck.java`: the cases below.
- `docs/react-screens.md`.
- `mcp-server-rs/compare-with-java.py` compares with the old Java server, which does not get these inputs. Check
  whether it needs to allow for the difference.

No database change.

### Checks

- A save without `files` changes `apis` and leaves every file byte for byte.
- A save without `files` for a new screen is refused.
- Several files: add, replace and remove in one call. One bad path leaves the draft unchanged.
- `screen_get` with neither input answers as before. With `path` it returns only that file.
- Every old form of the three calls still works.

## Step 2: screens in the header

`menu_save` gets an optional input `place`: `side` (default) or `header`. A header entry's screen is shown in the top
bar, beside the user's name, on every page. It is not listed in the side menu.

Rules:

- A header entry needs a React screen.
- It names requirements like any entry, and only users of the linked roles see it.
- At most three header entries. The bar is small.
- A header screen that fails to load must leave the rest of the header working.
- The screen gets no `params`. `request` and `open` work as on any screen.

### Changes

- Platform migration `V26`: `adm_menu.place`, not null, default `side`. Add the column to the change record.
- `MenuController.java`: accept, check and return `place`.
- `tools.json` and `tools.rs`: the new input.
- `frontend/src/api.ts`, `Shell.tsx`, `SideMenu.tsx`: show header entries in the bar.
- `MenuCheck.java`, `docs/menus.md`.

### The language switch, once this is built

The application's builder makes it with the existing tools:

1. A small React screen with `GET` and `PUT /api/s/access/language` in `apis`.
2. On load it reads the user's language. If it differs from `localStorage` `vf-lang`, it writes it and reloads the page.
3. On a change it saves with `PUT`, writes `vf-lang` and reloads.
4. `menu_save` with `place: "header"`.

Converted screens keep reading `vf-lang`. They do not need the language routes, except a screen that sets the company
default. A reload loses whatever was typed and not saved.

## Limits

- `apis` guards against mistakes and helps review. It is not a security wall: screen code runs in the host's page and
  can call `fetch` directly. Services must check the user's role themselves.
- A header screen runs for its users on every page, so a faulty one affects the whole application.
- Menu titles, "Home", "Change password" and the sign-in page stay in one language.
- Not covered: settings and secrets for outside systems, extra Java libraries, public routes such as webhooks.

## Order

1. Step 1, then review.
2. Step 2, then review.

Work starts on its own branch after the uncommitted work on `security-password-headers` is committed. An installed box
gets the changes only with a new release (`docs/installer.md`). An MCP client may need to reconnect to see the new
inputs.

## Not verified

- Whether the live box offers `screen_file_save`.
- What the application's `/api/s/access/language` routes answer, and which roles may call them.
