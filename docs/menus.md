# The main app's menu

28 November 2026.

A menu entry has a code (`journals`, used in the page address `#m/journals`), a title, a position and one or more
requirement codes. Nothing else is stored.

| What | Follows from |
| --- | --- |
| Who sees an entry | Roles with an agreed `can` link to one of its requirements. `ADMIN` has no links, so it adds nothing |
| Where it sits | The requirements' module: the top module is a group, a module under it a heading in the group. Entries without a module come first |
| Order in a group | Position, then code |

- All requirements of an entry are in one module. If one is moved later, the module of the first code counts.
- Saving requirements that no role can use is refused. If the links are dropped later, the entry stays but nobody
  sees it; `menu_list` shows empty `roles`.
- An entry does not count as implementing a requirement.
- **Hiding an entry protects nothing.** Each service checks the roles itself.

## Tools and APIs

| MCP tool | API | Sign-in |
| --- | --- | --- |
| `menu_list` | `GET /api/menus` | No |
| `menu_save` (reason) | `POST /api/menus` | No |
| `menu_remove` (reason) | `POST /api/menus/{code}/remove` | No |
| | `GET /api/menu`: the signed-in user's entries | Yes |

## Change record

Triggers record creation, title, position, each requirement added or removed, and removal. The admin app's
**Changes** tab shows them (filter **Menus**, also found by item code and module), as does `change_list`.

## Where it lives

Tables `adm_menu`, `adm_menu_requirement` (`V13`), `MenuController.java`, `MenuTools.java`, and
`frontend/src/SideMenu.tsx`, `MenuPage.tsx`. Test: `MenuCheck` in `box/check.sh`.

## Not built

Screens: an entry opens a placeholder. Pages described as data are the next step.
