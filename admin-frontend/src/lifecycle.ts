// Where each requirement stands on its way to the user: defined, built, tested, live. Pure functions over what the
// admin API already returns (requirements, /implementations progress, /test-coverage), so they can be checked
// without a server (admin-frontend/checks/lifecycle.check.ts).

import { buildCoverage, type Coverage, type Node, type Status } from "./coverage.ts";
import type { Item, ProgressRow, Release, Service } from "./api";
import type { Module } from "./modules";

/** The types that are built and tested: the ones that have a progress. */
export const BUILT_TYPES = ["functional_requirement", "business_rule", "non_functional"];

export type Stage = "defined" | "built" | "tested" | "live";
export const STAGES_IN_ORDER: Stage[] = ["defined", "built", "tested", "live"];

export const STAGE_TEXT: Record<Stage, { title: string; note: string }> = {
  defined: { title: "Defined", note: "agreed with the user" },
  built: { title: "Built", note: "something implements it" },
  tested: { title: "Tested", note: "every criterion passes on what runs" },
  live: { title: "Live", note: "marked complete, and in use" },
};

export type Row = {
  item: Item;
  /** not started, in progress, complete or outdated. */
  progress: string;
  links: number;
  /** The status the Quality tab shows for it. */
  test: Status;
  criteria: number;
  passing: number;
  defined: boolean;
  built: boolean;
  tested: boolean;
  live: boolean;
};

/** One row for each requirement that is built and not dropped. */
export function lifecycle(items: Item[], progress: ProgressRow[], coverage: Coverage): Row[] {
  const stands = new Map(progress.map((p) => [p.code, p]));
  const tests = new Map<string, Node>();
  const walk = (node: Node) => {
    if (node.kind === "requirement" && node.code) tests.set(node.code, node);
    node.children.forEach(walk);
  };
  buildCoverage(coverage).forEach(walk);

  return items
    .filter((item) => BUILT_TYPES.includes(item.type) && item.status !== "dropped")
    .map((item) => {
      const p = stands.get(item.code);
      const node = tests.get(item.code);
      const counts = node?.counts;
      const criteria = counts ? counts.passed + counts.failed + counts.stale + counts.notrun + counts.uncovered : 0;
      const test: Status = node?.status ?? "uncovered";
      return {
        item,
        progress: p?.progress ?? "not started",
        links: p?.links ?? 0,
        test,
        criteria,
        passing: counts?.passed ?? 0,
        defined: item.status === "agreed",
        built: !!p && p.progress !== "not started",
        tested: test === "passed",
        live: p?.progress === "complete",
      };
    });
}

export type Tally = Record<Stage, number> & { total: number };

export const tally = (rows: Row[]): Tally => ({
  total: rows.length,
  defined: rows.filter((r) => r.defined).length,
  built: rows.filter((r) => r.built).length,
  tested: rows.filter((r) => r.tested).length,
  live: rows.filter((r) => r.live).length,
});

export const percent = (part: number, whole: number) => (whole ? Math.round((part / whole) * 100) : 0);

/**
 * Named ways to narrow the requirements, used in the address as lens=name. A stage name keeps what has reached the
 * stage; "no-" keeps what is at the stage before but not at this one.
 */
export const LENSES: Record<string, { label: string; keep: (row: Row) => boolean }> = {
  defined: { label: "Defined", keep: (r) => r.defined },
  built: { label: "Built", keep: (r) => r.built },
  tested: { label: "Tested", keep: (r) => r.tested },
  live: { label: "Live", keep: (r) => r.live },
  "no-built": { label: "Agreed, not built", keep: (r) => r.defined && !r.built },
  "no-tested": { label: "Built, not tested", keep: (r) => r.built && !r.tested },
  "no-live": { label: "Built, not live", keep: (r) => r.built && !r.live },
  failing: { label: "Failing tests", keep: (r) => r.test === "failed" },
  stale: { label: "Tests run on an older version", keep: (r) => r.test === "stale" },
  outdated: { label: "Changed after it was built", keep: (r) => r.progress === "outdated" },
  nocriteria: { label: "Without acceptance criteria", keep: (r) => r.criteria === 0 },
};

/** The codes a lens keeps. An unknown lens keeps everything. */
export const lensCodes = (rows: Row[], lens: string): Set<string> =>
  new Set(rows.filter(LENSES[lens]?.keep ?? (() => true)).map((r) => r.item.code));

/** The address of the requirements, narrowed by a module, a release and a lens. */
export function requirementsHref(narrow: { module?: string; release?: string; lens?: string }): string {
  const query = new URLSearchParams();
  if (narrow.module) query.set("module", narrow.module);
  if (narrow.release) query.set("release", narrow.release);
  if (narrow.lens) query.set("lens", narrow.lens);
  return `#requirements${query.size ? `?${query}` : ""}`;
}

export type Group = { key: string; name: string; depth: number; rows: Row[]; href: (lens?: string) => string };

/** Modules (sub-modules under their parent, a parent counting what is under it) or releases, each with its rows. */
export function groupRows(rows: Row[], by: "module" | "release", modules: Module[], releases: Release[]): Group[] {
  if (by === "release") {
    const groups: Group[] = releases.map((r) => ({
      key: r.code, name: `${r.code} ${r.name}`, depth: 0, rows: rows.filter((row) => row.item.release === r.code),
      href: (lens) => requirementsHref({ release: r.code, lens }),
    }));
    groups.push({
      key: "none", name: "No release", depth: 0, rows: rows.filter((row) => !row.item.release),
      href: (lens) => requirementsHref({ release: "none", lens }),
    });
    return groups.filter((g) => g.rows.length);
  }
  const below = (code: string): string[] => [code, ...modules.filter((m) => m.parent === code).flatMap((m) => below(m.code))];
  const groups: Group[] = [];
  const add = (module: Module, depth: number) => {
    const codes = new Set(below(module.code));
    groups.push({
      key: module.code, name: module.name, depth, rows: rows.filter((r) => r.item.module && codes.has(r.item.module)),
      href: (lens) => requirementsHref({ module: module.code, lens }),
    });
    modules.filter((m) => m.parent === module.code).forEach((m) => add(m, depth + 1));
  };
  modules.filter((m) => !m.parent).forEach((m) => add(m, 0));
  groups.push({
    key: "SHARED", name: "No module", depth: 0, rows: rows.filter((r) => !r.item.module),
    href: (lens) => requirementsHref({ module: "SHARED", lens }),
  });
  return groups.filter((g) => g.rows.length);
}

export type Attention = { key: string; mark: string; label: string; count: number; examples: string[]; href: string };

/** What a product owner should look at first. Entries with nothing in them are left out. */
export function attention(rows: Row[], services: Service[], oldPages: string[] = []): Attention[] {
  const some = (lens: string, mark: string, label: string): Attention => {
    const found = rows.filter(LENSES[lens].keep).map((r) => r.item.code);
    return { key: lens, mark, label, count: found.length, examples: found.slice(0, 4), href: requirementsHref({ lens }) };
  };
  const drafts = services.filter((s) => s.draftDiffers);
  const broken = services.filter((s) => s.problem);
  return [
    some("failing", "✗", "requirements with failing tests"),
    { key: "problem", mark: "✗", label: "services that could not start", count: broken.length, examples: broken.slice(0, 4).map((s) => s.name), href: "#services" },
    some("stale", "▒", "requirements whose tests ran on an older version"),
    some("outdated", "⚠", "requirements changed after they were built"),
    { key: "drafts", mark: "◔", label: "services with a draft that is not deployed", count: drafts.length, examples: drafts.slice(0, 4).map((s) => s.name), href: "#services" },
    { key: "guide", mark: "▒", label: "guide pages out of date", count: oldPages.length, examples: oldPages.slice(0, 4), href: "#guide?status=out of date" },
    some("nocriteria", "○", "requirements without acceptance criteria"),
    some("no-built", "·", "agreed requirements that nothing implements"),
  ].filter((a) => a.count > 0);
}
