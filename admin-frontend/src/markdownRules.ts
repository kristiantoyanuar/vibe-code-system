// How written text is read (docs/documents-reader-plan.md): heading levels, and where a link or picture may lead.
// Pure functions, checked by admin-frontend/checks/markdown.check.ts.

/** The part of a Markdown tree used here. */
export type Node = { type: string; depth?: number; value?: string; children?: Node[]; data?: { hName?: string; hProperties?: Record<string, unknown> } };

const words = (node: Node): string => node.value ?? node.children?.map(words).join("") ?? "";

/** A heading's name in an address, made as GitHub makes it, so that links written for there work here. */
export const slug = (text: string): string => text.trim().toLowerCase().replace(/[^\p{L}\p{N}\p{M} _-]/gu, "").replace(/ /g, "-");

/**
 * Drops a first heading that repeats the page's title, and places the other headings under that title: the highest
 * level in the text becomes h3, and the levels below it keep their distance.
 */
export function headings(title?: string) {
  return (tree: Node) => {
    const first = tree.children?.[0];
    if (title && first?.type === "heading" && first.depth === 1 && words(first).trim() === title.trim()) {
      tree.children!.shift();
    }
    const found: Node[] = [];
    const visit = (node: Node) => {
      if (node.type === "heading") found.push(node);
      node.children?.forEach(visit);
    };
    visit(tree);
    const top = Math.min(...found.map((h) => h.depth!));
    const taken = new Set<string>();
    for (const h of found) {
      const base = slug(words(h)) || "section";
      let name = base;
      for (let n = 1; taken.has(name); n++) name = `${base}-${n}`;
      taken.add(name);
      h.data = { ...h.data, hName: `h${Math.min(6, h.depth! - top + 3)}`, hProperties: { "data-section": name, tabIndex: -1 } };
    }
  };
}

/** The part of react-markdown's page tree used here. */
export type Element = { tagName?: string; value?: string; properties?: { className?: unknown }; children?: Element[] };

/** The text of a `pre` that holds a mermaid block, or null for any other code. */
export function diagramSource(pre: Element): string | null {
  const code = pre.children?.[0];
  const names = code?.properties?.className;
  if (code?.tagName !== "code" || !Array.isArray(names) || !names.includes("language-mermaid")) return null;
  return code.children?.map((c) => c.value ?? "").join("") ?? "";
}

export type Link =
  | { kind: "document"; href: string }
  | { kind: "missing" }
  | { kind: "external"; href: string }
  | { kind: "footnote"; id: string }
  | { kind: "section"; slug: string }
  | { kind: "text" };

/**
 * Where a link leads. The address after # names a tab of this app, so an anchor is followed by scrolling to that
 * heading, and a relative link, which would lead away from the page, stays text. `documents` is the codes of the
 * pages that exist and `base` their tab, given by the two readers: documents and the user guide.
 */
export function link(href: string, documents?: ReadonlySet<string>, base = "#documents"): Link {
  const code = /^doc:([a-z][a-z0-9-]{1,59})$/.exec(href)?.[1];
  if (code) {
    if (!documents) return { kind: "text" };
    return documents.has(code) ? { kind: "document", href: `${base}/${code}` } : { kind: "missing" };
  }
  if (/^(https?:\/\/|mailto:)/i.test(href)) return { kind: "external", href };
  // The footnotes of remark-gfm; `clobber` in Markdown.tsx makes these begin with "note".
  if (/^#note/.test(href)) return { kind: "footnote", id: href.slice(1) };
  if (href.length > 1 && href.startsWith("#")) {
    let name = href.slice(1);
    try { name = decodeURIComponent(name); } catch { /* a lone % stays as written */ }
    return { kind: "section", slug: name.toLowerCase() };
  }
  return { kind: "text" };
}

/** Why a picture is not loaded, or "" when it may be. Only https: a browser may block anything else. */
export function pictureProblem(src: string): string {
  if (/^https:\/\//i.test(src)) return "";
  if (STORED.test(src)) return "";
  if (/^image:/.test(src)) return "This is not the name of a stored picture";
  return "Only https picture addresses are loaded";
}

const STORED = /^image:([0-9a-f]{64})$/;

/** Where a picture that may be shown is read from: a stored one through the admin API. */
export const pictureAddress = (src: string): string => src.replace(STORED, "/admin-api/document-images/$1");
