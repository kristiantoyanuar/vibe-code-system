// The Screens tab rules (docs/screens-design.md, step 7): test state of a screen, the gate of a version, the APIs of a
// page, the draft against the live version, the list filters. Pure functions over what /admin-api/screens and
// /admin-api/test-coverage return, so they can be checked without a server (admin-frontend/checks/screens.check.ts).
// The test status itself is the Quality tab's rule (coverage.ts), not repeated here.
import { allSuites, resultStatus, subjectKind, testKey, worst, type Coverage, type Status, type Suite } from "./coverage.ts";

/** One screen in the list: GET /screens. `apis` and `scenarios` are the draft's; `requirements` are the live version's. */
export type ScreenRow = {
  name: string;
  kind: string;
  title: string;
  liveVersion: number | null;
  scenarios: number;
  draftDiffers: boolean;
  requirements: string[];
  apis: string[];
  menuEntries: string[];
};

/** A deployed version. `gateRunId` is the test run that let it through; with `testsSkippedReason` set, no run was made. */
export type ScreenVersion = {
  version: number;
  note: string;
  requirements: string[];
  testsSkippedReason: string | null;
  gateRunId: number | null;
  created_at: string;
};

export type PageDefinition = Record<string, unknown>;

/** GET /screens/{name}: the draft, or the version asked for, with all versions. */
export type ScreenDetail = {
  name: string;
  liveVersion: number | null;
  versions: ScreenVersion[];
  definitionOf: string;
  definition: PageDefinition;
  scenarios: Record<string, PageDefinition>;
};

/** What POST /screens/{name}/preview answers. The picture is base64 and is kept in memory only. */
export type ScreenPreview = {
  screen: string;
  version: string;
  role: string;
  mediaType: string;
  image: string;
  note: string;
  notes: string[];
  milliseconds: number;
};

export const KINDS = ["table", "form", "detail", "react"];

/** A page or a scenario as text with two spaces of indent, the way the Git copy keeps it. */
export const pretty = (value: unknown): string => JSON.stringify(value, null, 2);

/** The scenarios of a screen that belong to the Quality tab: its browser scenarios, in any version. */
export const suitesOf = (coverage: Pick<Coverage, "suites" | "catalog">, name: string): Suite[] =>
  allSuites(coverage).filter((s) => subjectKind(s) === "screen" && s.service === name);

/** The state of a screen's tests. `status` is null when there is nothing to say: not live, or no scenario. */
export type TestState = { status: Status | null; suites: Suite[]; lastRunAt: string | null; note: string };

/**
 * Summarizes the scenarios stored in the running version using the Quality tab's status rules.
 * Keep the other suites available for the drawer's scenario history.
 */
export function testState(row: Pick<ScreenRow, "name" | "liveVersion">, coverage: Pick<Coverage, "suites" | "catalog">): TestState {
  const suites = suitesOf(coverage, row.name);
  if (row.liveVersion === null) return { status: null, suites, lastRunAt: null, note: "not deployed" };
  const liveKeys = new Set((coverage.catalog ?? []).filter((s) =>
    subjectKind(s) === "screen" && s.service === row.name && s.live_version === row.liveVersion).map(testKey));
  const liveSuites = suites.filter((s) => liveKeys.has(testKey(s)));
  const runs = liveSuites.map((s) => s.run_at).filter((at): at is string => at !== null).sort();
  const lastRunAt = runs.length ? runs[runs.length - 1] : null;
  if (!liveSuites.length) return { status: null, suites, lastRunAt, note: "no scenarios" };
  return { status: worst(liveSuites.map(resultStatus)), suites, lastRunAt, note: "" };
}

/** How a version got past the test gate of screen_deploy. */
export type Gate = { kind: "passed" | "skipped" | "none"; text: string };

export function gateOf(version: Pick<ScreenVersion, "testsSkippedReason" | "gateRunId">): Gate {
  if (version.testsSkippedReason) return { kind: "skipped", text: `skipped: ${version.testsSkippedReason}` };
  if (version.gateRunId !== null) return { kind: "passed", text: `passed (run #${version.gateRunId})` };
  return { kind: "none", text: "no scenarios" };
}

const isObject = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value);

/**
 * The APIs a page definition calls, as written in it ("GET /api/s/journal/entries"): the source, the form's load and
 * submit, and the actions of a detail page. Sorted, each once. The server lists the same for the draft (apis).
 */
export function apisOf(definition: PageDefinition): string[] {
  if (definition.kind === "react" && Array.isArray(definition.apis)) {
    return [...new Set(definition.apis.filter((api): api is string => typeof api === "string"))].sort();
  }
  const found = new Set<string>();
  const take = (value: unknown) => {
    if (isObject(value) && typeof value.api === "string") found.add(value.api);
  };
  take(definition.source);
  take(definition.load);
  take(definition.submit);
  if (Array.isArray(definition.actions)) definition.actions.forEach(take);
  return [...found].sort();
}

/** Parameters needed by the API that loads the page in the read-only preview. */
export function previewParameters(definition: PageDefinition): string[] {
  if (definition.kind === "react" && Array.isArray(definition.params)) {
    return [...new Set(definition.params.filter((parameter): parameter is string => typeof parameter === "string"))];
  }
  const request = definition.kind === "form" ? definition.load : definition.source;
  if (!isObject(request) || typeof request.api !== "string") return [];
  return [...new Set(Array.from(request.api.matchAll(/\{([a-z][A-Za-z0-9]*)\}/g), ([, name]) => name))];
}

/** A part of a screen that differs between its live version and its draft. */
export type Change = { title: string; before: string | null; after: string | null };

/** What the draft has that the live version does not: the page, and each stored scenario (added, changed or removed). */
export function draftChanges(
  live: { definition: PageDefinition; scenarios: Record<string, PageDefinition> },
  draft: { definition: PageDefinition; scenarios: Record<string, PageDefinition> },
): Change[] {
  const changes: Change[] = [];
  const { files: oldFiles, ...oldPage } = live.definition;
  const { files: newFiles, ...newPage } = draft.definition;
  const before = pretty(oldPage);
  const after = pretty(newPage);
  if (before !== after) changes.push({ title: "Page", before, after });
  const filesBefore = isObject(oldFiles) ? oldFiles : {};
  const filesAfter = isObject(newFiles) ? newFiles : {};
  const projectPaths = [...new Set([...Object.keys(filesBefore), ...Object.keys(filesAfter)])].sort();
  for (const path of projectPaths) {
    const was = Object.hasOwn(filesBefore, path) ? String(filesBefore[path]) : null;
    const now = Object.hasOwn(filesAfter, path) ? String(filesAfter[path]) : null;
    if (was !== now) changes.push({ title: `project/${path}`, before: was, after: now });
  }
  const names = [...new Set([...Object.keys(live.scenarios), ...Object.keys(draft.scenarios)])].sort();
  for (const name of names) {
    const was = name in live.scenarios ? pretty(live.scenarios[name]) : null;
    const now = name in draft.scenarios ? pretty(draft.scenarios[name]) : null;
    if (was !== now) changes.push({ title: `tests/${name}.json`, before: was, after: now });
  }
  return changes;
}

export type ScreenFilters = { text?: string; kind?: string; status?: string; draft?: string };

/**
 * Narrows the list. `status` is a test status of coverage.ts, or "none" for a screen with nothing to run or not live.
 * `draft` "1" keeps the screens whose draft differs from what runs. Text matches the name, title, requirement codes,
 * APIs and menu entries.
 */
export function filterScreens<T extends ScreenRow>(rows: T[], filters: ScreenFilters, state: (row: T) => TestState): T[] {
  const text = filters.text?.trim().toLowerCase();
  return rows.filter((row) => {
    if (filters.kind && row.kind !== filters.kind) return false;
    if (filters.draft === "1" && !row.draftDiffers) return false;
    if (filters.status && (state(row).status ?? "none") !== filters.status) return false;
    return !text || [row.name, row.title, ...row.requirements, ...row.apis, ...row.menuEntries].some((x) => x.toLowerCase().includes(text));
  });
}

/** The scenario's row in the Quality tab: the by-suite view with this test chosen. */
export const qualityLink = (suite: Pick<Suite, "service" | "subject_kind" | "test" | "kind">): string =>
  `#quality?view=suite&test=${encodeURIComponent(testKey(suite))}`;
