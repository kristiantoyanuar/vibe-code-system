import type { TreeNode } from "./treeRules";

// What of the user guide is in order (docs/admin-information-architecture.md, section 4). Pure functions over
// GET /admin-api/docs, checked by admin-frontend/checks/guide.check.ts.

export type GuidePage = {
  code: string;
  version: number;
  title: string;
  module: string | null;
  position: number;
  requirements: Record<string, number>;
  changed: string[];
  status: "current" | "out of date";
  updated_at: string;
  translations: Record<string, { version: number; title: string; status: "current" | "behind" }>;
};
export type Language = { code: string; name: string; main: boolean };
/** One saved version of a page, as it was: GET /admin-api/docs/{code}?version=N. */
export type GuideVersion = {
  version: number;
  title: string;
  module: string | null;
  requirements: Record<string, number>;
  body: string;
  reason: string;
  created_at: string;
  /** For a translation: the main language version it was made from. */
  source_version: number | null;
};
export type Guide = { languages: Language[]; pages: GuidePage[]; missing: { code: string; title: string; module: string | null; release: string | null }[] };

/** The requirements a page that is current explains. */
export const documented = (guide: Guide): Set<string> =>
  new Set(guide.pages.filter((p) => p.status === "current").flatMap((p) => Object.keys(p.requirements)));

export const pagesOf = (guide: Guide, code: string): GuidePage[] => guide.pages.filter((p) => code in p.requirements);

export const outOfDate = (guide: Guide): GuidePage[] => guide.pages.filter((p) => p.status === "out of date");

type Module = { code: string; name: string; parent: string | null };

/** The names of a module and those above it, outermost first; nothing for a page without a module. */
export function modulePath(modules: readonly Module[], code: string | null): string[] {
  const found: string[] = [];
  const seen = new Set<string>();
  for (let m = modules.find((x) => x.code === code); m && !seen.has(m.code); m = modules.find((x) => x.code === m!.parent)) {
    seen.add(m.code);
    found.unshift(m.name);
  }
  return found;
}

/**
 * The tree of the guide: pages without a module first, then the modules by code, each with its own pages and then its
 * modules. A module with no page under it is left out. The pages keep the order they come in.
 */
export function guideTree(pages: readonly GuidePage[], modules: readonly Module[], href: (code: string) => string,
  language?: string): TreeNode[] {
  const known = new Set(modules.map((m) => m.code));
  // `language` is a translation's code; a page without one keeps its main title and says so.
  const line = (p: GuidePage): TreeNode => ({
    key: p.code,
    title: (language && p.translations[language]?.title) || p.title,
    href: href(p.code),
    note: p.status === "current" ? translationGap(p, language) : p.status,
    children: [],
  });
  const pagesIn = (module: string | null) =>
    pages.filter((p) => (p.module && known.has(p.module) ? p.module : null) === module).map(line);
  const groups = (parent: string | null): TreeNode[] =>
    modules
      .filter((m) => (m.parent && known.has(m.parent) ? m.parent : null) === parent)
      .sort((a, b) => a.code.localeCompare(b.code))
      .map((m) => ({ key: `module:${m.code}`, title: m.name, children: [...pagesIn(m.code), ...groups(m.code)] }))
      .filter((node) => node.children.length > 0);
  return [...pagesIn(null), ...groups(null)];
}

/** A version as lines of text, so that two can be compared: what is recorded about the page, then its text. */
export const snapshot = (v: GuideVersion): string =>
  [
    v.title,
    // A translation records only what it was made from: module and requirements are the main page's.
    ...(v.source_version
      ? [`Translated from: v${v.source_version}`]
      : [
          `Module: ${v.module ?? "None"}`,
          `Explains: ${Object.entries(v.requirements).map(([code, version]) => `${code} v${version}`).sort().join(", ")}`,
        ]),
    "",
    v.body,
  ].join("\n");

/** What a page's translation into `language` lacks; nothing when it is up to date, or `language` is the main one. */
export function translationGap(page: GuidePage, language: string | undefined): "not translated" | "translation behind" | undefined {
  if (!language) return undefined;
  const translation = page.translations[language];
  return !translation ? "not translated" : translation.status === "behind" ? "translation behind" : undefined;
}
