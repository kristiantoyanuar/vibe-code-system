# Documents reader

2 January 2027 · All five steps built (2 January 2027), awaits review

How the Markdown pages of the [document workspace](document-workspace-plan.md) are shown. Mockup:
[documents-page-mockup.html](documents-page-mockup.html).

## Decisions

- Markdown is read by `react-markdown` with `remark-gfm`. Raw HTML stays text. The same renderer shows the user guide,
  the technical reference and service READMEs.
- Pictures can be stored in the box (`image:<id>`) or loaded from an `https` address, without telling that site the
  app's address. Agents upload; the admin app stays read only.
- Mermaid code blocks are drawn, in Mermaid's `strict` mode. This is the one place where produced markup is inserted.
- The layout follows the room the reader has, not the window width, and the tree remembers its open branches.

## Steps

1. Renderer and styles: headings, spacing, lists, tables, pictures from the web. **Built.**
2. Mermaid diagrams, loaded only for a page that has one. **Built.**
3. Stored pictures. **Built.** `V34` (`adm_document_image`, named by SHA-256, never changed or removed);
   `document_image_save` (full MCP access) takes SVG text or small base64, or answers with an upload address.
   `PUT /api/document-images/upload/<token>` is public (`PublicPort.java`, `nginx.conf`, no install password): the
   token is random, good for one try within 10 minutes, and kept in memory; 5 MB at most. Pictures are read only
   through `/admin-api/`.
4. Layout and tree: adapts to the side menu, sticky tree, open branches remembered, a new page opens at the top.
   **Built.** Below 44rem of room the tree opens over the page. Opening a page opens the branches above it.
5. "On this page" and links to sections. **Built.** The list floats and shows on scroll, hover or keyboard focus;
   a pin keeps it beside the text (remembered, needs 66rem of room). Below 44rem it is folded into the page. `[text](#section-name)` (names as GitHub makes them) and
   `#documents/<code>?at=<name>`. No links to a section of another page: guidance links stay `doc:<code>`.
