# React project screens

A screen with `kind: "react"` owns its full content area. The existing JSON screen kinds still use the shared renderer. Both use the same menu, role rules, requirements, version history, and test gate.

## Upload and publish

Use `screen_save` to create a project or replace several files together. The `definition` argument is a JSON object.

```json
{
  "kind": "react",
  "title": "Journal detail",
  "params": ["id"],
  "apis": ["GET /api/s/journal/entries/{id}"],
  "opens": ["journal-list"],
  "files": {
    "Screen.tsx": "import './screen.css'; export default function Screen({ params, open }) { return <main><h1>Journal {params.id}</h1><button onClick={() => open('journal-list')}>All journals</button></main> }",
    "screen.css": "main { padding: var(--cds-spacing-07, 2rem); }"
  }
}
```

- For an existing React draft, `screen_save` without `files` keeps them. Send all the settings: a left out `apis`, `opens` or `params` is removed.
- `screen_file_save` replaces one file by relative path. Omit `content` to remove it. With `files` (a map of path to content, `null` to remove) it changes several at once, all or none.
- `screen_get` reads the source and scenarios of the draft or a numbered version. `files: false` leaves the contents out and lists `fileNames` with their sizes; `path` answers that one file as `file`.
- A screen can also be shown in the header: `menu_save` with `place: "header"` (`menus.md`). Each screen's stylesheet reaches its own content only.
- `screen_check` verifies the declared routes and destinations, then bundles the code. The build reports syntax and import errors. The compiler transpiles TypeScript, so a project can run a separate type check during local development.
- `screen_preview` renders a compiled draft or the live version as a selected role. `screen_test` runs saved scenarios. Both use the optional browser add-on. React scenarios inspect the mounted screen and can click buttons or table rows. The runner blocks writes at the network layer.
- `screen_deploy` builds the current draft, runs the gate against that bundle, then stores the source and bundle and switches the live version in one transaction. A failed build or gate keeps serving the previous version. `dry_run` builds and reports what would be tested.
- To roll back, call `screen_deploy` with `from_version`, a note, and the requirement codes. This publishes the selected source and scenarios as a new version and runs the gate. It reuses compatible stored bundles and rebuilds older projects from their saved source. Use the same command with the current live version to republish screens built before the inline runtime. The saved draft can still be edited separately.
- Use `menu_save` with the screen name to expose an entry. Declared `opens` destinations participate in the existing role and menu reachability rules.

## Project contract

`Screen.tsx` exports a React component as its default export. The platform passes these props.

| Prop | Behavior |
| --- | --- |
| `params` | An object with string values from the screen address. The definition's optional `params` array provides fields in the admin preview. |
| `request(method, path, body?)` | Calls a declared service route through the parent app, using the signed-in user's session. Paths can include a query string. The promise resolves with the JSON response or rejects with an error. |
| `open(name, params?)` | Opens a destination declared in `opens`. Navigation values are strings. |

The project can import relative TSX, TypeScript, JavaScript, CSS, JSON, and supported assets. Send raster images and fonts as base64. SVG files use text. A project supports up to 100 files and 2 MiB of uploaded definition. The generated JavaScript and CSS support up to 5 MiB combined.

React and React DOM are supplied by the builder. For additional packages, upload `package.json` and `package-lock.json` together. Use npm lockfile version 3 and integrity-pinned packages from the public npm registry. The build uses a fixed esbuild configuration in a temporary directory. Package lifecycle scripts and project build plugins are disabled. The box needs registry access for projects with npm dependencies. Running a published screen only needs the stored bundle.

The app mounts the screen inside its main content area, where it shares the application's IBM Carbon stylesheet, typography, and theme tokens. Project stylesheet selectors are scoped to the screen content. The `request` and `open` props check the screen's manifest. Screen JavaScript runs with the same browser privileges as the app itself, so publish only trusted source and dependencies.

The Git copy includes each deployed project's source under `screens/<name>/project/`, with binary assets saved as `.base64` files. PostgreSQL also holds the compiled bundle for restarts and compatible rollbacks.
