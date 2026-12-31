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
};
export type Guide = { pages: GuidePage[]; missing: { code: string; title: string; module: string | null; release: string | null }[] };

/** The requirements a page that is current explains. */
export const documented = (guide: Guide): Set<string> =>
  new Set(guide.pages.filter((p) => p.status === "current").flatMap((p) => Object.keys(p.requirements)));

export const pagesOf = (guide: Guide, code: string): GuidePage[] => guide.pages.filter((p) => code in p.requirements);

export const outOfDate = (guide: Guide): GuidePage[] => guide.pages.filter((p) => p.status === "out of date");
