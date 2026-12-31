// What stands between a release and its users (docs/admin-information-architecture.md, section 5). Pure functions over
// what the admin API already returns, so they can be checked without a server (admin-frontend/checks/releases.check.ts).

import type { Item, Link, Release } from "./api";
import { requirementsHref, tally, type Row, type Tally } from "./lifecycle.ts";

export type Question = { code: string; title: string; blocks: string[] };

export type Summary = {
  release: Release;
  /** The release's requirements that are built and tested, as on Overview. */
  rows: Row[];
  counts: Tally;
  failing: string[];
  withoutCriteria: string[];
  /** Questions not yet answered that block a requirement of the release. */
  questions: Question[];
  /** Functions of the release, and those of them with no current guide page. A warning, not a blocker. */
  functions: number;
  undocumented: string[];
  ready: boolean;
};

/** A question is answered when it is agreed; a dropped one no longer matters. */
export function openQuestions(items: Item[], blocks: Link[], release: string): Question[] {
  const inRelease = new Set(items.filter((i) => i.release === release && i.status !== "dropped").map((i) => i.code));
  return items
    .filter((i) => i.type === "question" && i.status === "draft")
    .map((q) => ({
      code: q.code,
      title: q.title,
      blocks: blocks.filter((l) => l.status !== "dropped" && l.from === q.code && inRelease.has(l.to)).map((l) => l.to),
    }))
    .filter((q) => q.blocks.length);
}

export function summarizeRelease(
  release: Release, rows: Row[], items: Item[], blocks: Link[], written: Set<string> = new Set(),
): Summary {
  const mine = rows.filter((r) => r.item.release === release.code);
  const failing = mine.filter((r) => r.test === "failed").map((r) => r.item.code);
  const withoutCriteria = mine.filter((r) => r.criteria === 0).map((r) => r.item.code);
  const questions = openQuestions(items, blocks, release.code);
  const counts = tally(mine);
  const functions = mine.filter((r) => r.item.type === "functional_requirement").map((r) => r.item.code);
  return {
    release,
    rows: mine,
    counts,
    failing,
    withoutCriteria,
    questions,
    functions: functions.length,
    undocumented: functions.filter((code) => !written.has(code)),
    ready: counts.total > 0 && counts.live === counts.total && !failing.length && !questions.length,
  };
}

export type Blocker = { key: string; count: number; label: string; href: string };

export function blockers(s: Summary): Blocker[] {
  const release = s.release.code;
  return [
    { key: "failing", count: s.failing.length, label: "with failing tests", href: requirementsHref({ release, lens: "failing" }) },
    { key: "nocriteria", count: s.withoutCriteria.length, label: "without acceptance criteria", href: requirementsHref({ release, lens: "nocriteria" }) },
    { key: "no-live", count: s.counts.total - s.counts.live, label: "not live yet", href: requirementsHref({ release }) },
    { key: "questions", count: s.questions.length, label: "open questions", href: `#releases/${release}` },
  ].filter((b) => b.count > 0);
}
