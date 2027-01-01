# Customizing the platform from an MCP client

Design, 2027-01-01. **Build steps 1 and 2 are built** (branch `customization`, await review): `V30`,
`GET /api/appearance` (public), `appearance_get`, `appearance_save`, `appearance_reset`; app name and description,
theme, colours, font, corners and the sign-in page. Colours that would hide text are refused. The loading screen is a
plain spinner with no setting: `index.html` is shown before the settings are read. **Step 3 is built too**: logo,
favicon and sign-in picture (`V31`, `appearance_image_save`) and custom CSS. SVG is accepted when it holds no script
or outside link, and is served sandboxed; custom CSS may not use `url()` at all. A large PNG or JPEG is hard to send
as base64 from a chat client: an upload in the admin app is a possible addition. Screenshots were taken against a
stand-in server; the tools have not been called through a running MCP server. **Step 4 is built**: `V32`, user email
(`user_save`), `SETTINGS_KEY` in `db.env` (`compose.yaml` takes it from `.env`), `mail_*` tools, `dev.superengineer.api.Mail`.
A change of mail server or user forgets the stored password. Tried against a stand-in server without encryption or
sign-in; no real provider yet. Password reset by email is not built. Steps 5 to 7 are not built. Replaces the platform upgrade design of the same day: the user chose settings
that a client changes, so that the release mechanism stays as it is.

## Goal

An MCP client makes the platform look and connect the way one installation needs, without changing source code.
Settings are data in the database: upgrades keep them, and box export and import carry them.

## Rules

- Only `full` MCP access changes a setting.
- Each change keeps the earlier version and who made it, and can be undone by a tool.
- **Secrets** (SMTP password, SFTP key, SSO client secret) are write-only: a client sets and tests them and never reads
  them back. They are stored encrypted with a key kept in a root-owned file, outside the database. An export therefore
  holds no usable secret, and they are entered again after a move.
- A setting that guards sign-in has fixed limits that no client can go past.
- The admin app keeps its standard look, so there is always a readable page to work from.

## 1. Brand, sign-in page and `index.html`

| Area | Settings |
|---|---|
| Brand | App name, logo, favicon, Carbon theme (four), colours, font, corner roundness |
| Sign-in page | Background, logo, heading, welcome text, notice, layout (centred or split) |
| `index.html` | Title, favicon, description, loading screen |
| Custom CSS | For what the settings do not cover. No `@import`, no outside `url()` |

Tools: `appearance_get`, `appearance_save`, `appearance_reset`.

The pages read the settings before sign-in, so this adds a public path (`PublicPort.java`, `box/nginx.conf`,
`box/nginx-check.sh`). Images are kept in the database, with limits on size and type; SVG is refused or cleaned.

## 2. No-reply email

Settings: SMTP server, port, encryption, user, password, sender name and address.

Has to be built: an email address on each user (`sec_user` has none today), sending with retry, a send log, templates,
use from service code, and a test tool. Password reset by email comes after.

Tools: `mail_settings_get`, `mail_settings_save`, `mail_test`, `mail_log_list`.

Admin app, Settings, Email (ADMIN only): the same settings for Gmail (account and app password only) or any other mail
server, a test message, recent messages and the record of changes. A change made there is recorded with the signed-in
user's name. Templates are MCP only.

The platform does not install a mail server of its own, and `install.sh` does not ask for these settings (user
decisions 2027-01-01): they are set on the admin app's Email page, which keeps the password out of the chat, or
through the MCP tools.

## 3. File storage over SFTP

SFTP, not FTP (user decision): FTP sends the password and files unencrypted.

Settings: server, port, user, private key, the server's host key, base folder. The host key must match.

Has to be built: upload and download through the platform, a record of each file, use from service code, a file field
on screens, access rules, size limits. A browser never connects to the SFTP server. A database backup or box export
does not include the files.

Tools: `storage_settings_get`, `storage_settings_save`, `storage_test`.

## 4. Single sign-on

OpenID Connect, starting with Google and Microsoft. Settings: provider, client id, client secret, allowed domains.

- A person signs in this way only if an administrator already created their user. No user is made automatically.
- The user is matched by email address the first time, then by the provider's own identifier.
- Roles stay in the platform.
- Password sign-in stays on for `ADMIN`, so a wrong setting cannot lock everyone out.

Needs a public HTTPS domain, new public paths and the email address from section 2.

Tools: `sso_settings_get`, `sso_settings_save`, `sso_test`.

## 5. Region, home page and layout

| Area | Settings |
|---|---|
| Region | Language, time zone, date, number and currency formats |
| Home page | The screen that opens after sign-in, by role; announcement banner |
| Layout | Side menu open or collapsed, group order and icons, footer |
| Security | Session length, password length, lock after failed sign-ins, each within fixed limits |

Region is the largest part: every screen that shows a date or number has to follow it, React screens included.

## Not covered

Behaviour of the platform itself, webhooks, outside APIs and scheduled jobs. Application behaviour stays with screens,
services and menus.

## Build steps

Review after each.

1. Settings storage with history, and the app name.
2. Theme, colours, sign-in page and `index.html`.
3. Logo, favicon and custom CSS.
4. Encrypted secrets, user email address, no-reply email.
5. Single sign-on.
6. SFTP storage.
7. Region, home page and layout.

## Open decisions

1. SSO: Google, Microsoft or both first?
2. May `ADMIN` users also sign in with SSO to the admin app, or by password only?
3. Which email provider and which SFTP server will be used to test?
