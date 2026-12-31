# The main app's menu

28 November 2026.

A menu entry has a code (`journals`, used in the page address `#m/journals`), a title, a position, one or more
requirement codes and optionally a section and a screen. Nothing else is stored.

| What | Follows from |
| --- | --- |
| Who sees an entry | Roles with an agreed `can` link to one of its requirements. `ADMIN` has no links, so it adds nothing |
| Where it sits | The requirements' module is its group, such as General Ledger. The module above is not shown. Entries without a module come first |
| Heading in the group | The entry's section, such as Reports (up to 40 characters). Entries without one come first |
| Order in a group | Sections by the lowest position in them; entries by position, then code |

- All requirements of an entry are in one module. If one is moved later, the module of the first code counts.
- Saving requirements that no role can use is refused. If the links are dropped later, the entry stays but nobody
  sees it; `menu_list` shows empty `roles`.
- A section is only text on the entry (`V14`, user decision 28 November 2026: the side menu has no third level, and
  modules stop at two). Entries with the same text in a module share the heading. In `menu_save`, leaving `section`
  out keeps it and an empty one removes it.
- An entry does not count as implementing a requirement.
- **Screen** (`V18`, 13 December 2026): an entry with a `screen` (a screen name, `screens-design.md`) opens that screen; one
  without opens the placeholder. `menu_save` refuses a name that is not a screen (draft or live). Left out keeps it, empty
  removes it. An entry whose screen is not deployed shows "Not available". `menu_list` and `/api/menu` show the field.
  The entry's roles also decide who may fetch the screen (`GET /api/screens/live/{name}`), and the screens it opens.
- **Place** (`V26`, 31 December 2026, `tool-changes-design.md`): `side` (the default) or `header`. A header entry is
  not in the side menu; its screen, which must be a React screen, is shown in the top bar on every page to the users
  who see the entry. At most three, ordered by position. `menu_save` leaving `place` out keeps it.
  - A header screen gets no `params`. One that cannot be read or fails to load leaves its place empty (the error is in
    the browser's console). One that stops being a React screen is not shown.
  - A test sign-in (`screen_preview`, `screen_test`) sees no header screens. Test a header screen as a page.
  - A new header entry shows at the next page change; a new version of its screen after a reload.
  - It runs for its users on every page, so review it as carefully as the host itself.
- **Hiding an entry protects nothing.** Each service checks the roles itself.

## Tools and APIs

| MCP tool | API | Sign-in |
| --- | --- | --- |
| `menu_list` | `GET /api/menus` | No |
| `menu_save` (reason) | `POST /api/menus` | No |
| `menu_remove` (reason) | `POST /api/menus/{code}/remove` | No |
| | `GET /api/menu`: the signed-in user's entries | Yes |

## Change record

Triggers record creation, title, section, screen, position, place, each requirement added or removed, and removal. The admin app's
**Changes** tab shows them (filter **Menus**, also found by item code and module), as does `change_list`.

## Where it lives

Tables `adm_menu`, `adm_menu_requirement` (`V13`), `MenuController.java`, `MenuTools.java`, and
`frontend/src/SideMenu.tsx`, `MenuPage.tsx`, `HeaderScreen.tsx`. Test: `MenuCheck` in `box/check.sh`.

## Not built

Screens are built (`screens-design.md`, steps 1 to 6). Not yet: the admin Screens tab (step 7).
