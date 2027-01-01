// How well the requirements are tested: status rules and roll-ups (docs/test-coverage-design.md). Pure functions over
// what GET /admin-api/test-coverage returns, so they can be checked without a server (admin-frontend/checks).

export type Status = "failed" | "stale" | "notrun" | "uncovered" | "nocriteria" | "passed";

/** From worst to best. A node shows the worst status among what is under it. */
export const ORDER: Status[] = ["failed", "stale", "notrun", "uncovered", "nocriteria", "passed"];

export const LABELS: Record<Status, string> = {
  failed: "Failed",
  stale: "Stale",
  notrun: "Not run",
  uncovered: "Not covered",
  nocriteria: "No criteria",
  passed: "Passed",
};

export type Tagged = {
  code: string;
  title: string;
  module: string | null;
  module_name: string | null;
  module_parent: string | null;
  release: string | null;
  priority: string | null;
};
export type Criterion = Tagged & { verifies: string[] };
export type Requirement = Tagged;

/** What a test belongs to: a service (Java tests, stored scenarios) or a screen (browser scenarios, step 6 of screens). */
export type SubjectKind = "service" | "screen";

/** The latest result of one test that names a code. */
export type Evidence = {
  code: string;
  /** The name of the service or screen the test belongs to. */
  service: string;
  /** Which of the two it is. Absent means a service (an answer from before screens had tests). */
  subject_kind?: SubjectKind;
  test: string;
  kind: string;
  outcome: string;
  proof: boolean;
  message: string | null;
  /** Null for a stored scenario that has never run (outcome "notrun"). */
  run_id: number | null;
  run_at: string | null;
  /** The deployed version whose files the run used; null for a draft that matched none, or the gate of a deploy. */
  run_version: number | null;
  /** "deploy" for the gate of a deploy, "manual" for service_test or screen_test; null if never run. */
  run_source: string | null;
  live_version: number | null;
  /** The run used exactly the live version's files (compared by fingerprint, not by version number). */
  on_live_version: boolean;
};

export type Unattributed = Omit<Evidence, "code" | "proof">;

/** One earlier result of a test. */
export type Past = {
  outcome: string; run_id: number; run_at: string; run_version: number | null; run_source: string; on_live_version: boolean;
};

/** A stored scenario (tests/*.json) of a running service or screen: its name and the codes it names. */
export type CatalogEntry = { service: string; subject_kind?: SubjectKind; test: string; kind: string; file: string; proves: string[]; live_version: number };

/** The kind of a test's subject; a service when the server does not say. */
export const subjectKind = (x: { subject_kind?: SubjectKind }): SubjectKind => x.subject_kind ?? "service";

/** One name for a service or a screen, which may share a name. */
export const subjectKey = (x: { service: string; subject_kind?: SubjectKind }): string => `${subjectKind(x)}:${x.service}`;

/** The address key of one test (the Quality tab's `test=` setting). */
export const testKey = (s: { service: string; subject_kind?: SubjectKind; test: string; kind: string }): string => `${subjectKey(s)}|${s.kind}|${s.test}`;

/**
 * One step of a scenario run, as ServiceTester (service scenarios: request, query, status) or ScreenTester (browser
 * scenarios: what, message; the outcome may be "blocked") stores it in adm_test_result.detail.
 */
export type Step = {
  step: number;
  outcome: string;
  what?: string;
  message?: string | null;
  as?: string;
  request?: string;
  status?: number;
  query?: string;
  response?: string;
  durationMs?: number;
  failures?: string[];
};

/** A test and its latest result in full, with its recent history, newest first. Java tests have no steps. */
export type Suite = Omit<Evidence, "code" | "proof"> & {
  duration_ms: number;
  proves: string[];
  steps: Step[] | null;
  history: Past[];
};

export type Coverage = {
  criteria: Criterion[];
  requirements: Requirement[];
  evidence: Evidence[];
  unattributed: Unattributed[];
  suites: Suite[];
  /** The stored scenarios of the services and screens that run. Java tests are known only once they have run. */
  catalog?: CatalogEntry[];
  services: { name: string; live_version: number | null }[];
  screens?: { name: string; live_version: number | null }[];
};

/**
 * Stored scenarios that have no result at all, as suites that say "not run". A scenario that ran once, on any version,
 * is not here: its result says stale or failed or passed.
 */
export function notRunSuites(data: Pick<Coverage, "suites" | "catalog">): Suite[] {
  return (data.catalog ?? [])
    .filter((c) => !data.suites.some((s) => subjectKey(s) === subjectKey(c) && s.test === c.test && s.kind === c.kind))
    .map((c) => ({
      service: c.service, subject_kind: subjectKind(c), test: c.test, kind: c.kind, outcome: "notrun", message: null, run_id: null, run_at: null,
      run_version: null, run_source: null, live_version: c.live_version, on_live_version: false, duration_ms: 0,
      proves: c.proves, steps: null, history: [],
    }));
}

/** The tests a page lists: those that have run, and the stored scenarios that have not. */
export const allSuites = (data: Pick<Coverage, "suites" | "catalog">): Suite[] => [...data.suites, ...notRunSuites(data)];

/** One piece of evidence for each code a never-run stored scenario names. Its status is "not run". */
export const notRunEvidence = (data: Pick<Coverage, "suites" | "catalog">): Evidence[] =>
  notRunSuites(data).flatMap(({ proves, duration_ms, steps, history, ...rest }) =>
    proves.map((code) => ({ ...rest, code, proof: false })),
  );

export const worse = (a: Status, b: Status): Status => (ORDER.indexOf(a) <= ORDER.indexOf(b) ? a : b);
export const worst = (statuses: Status[], none: Status = "uncovered"): Status => statuses.reduce(worse, statuses[0] ?? none);

/**
 * What one test's latest result says. Only a pass on the version now running is a pass; a pass on an older version is
 * stale. A failure on an older version is stale too: the code has changed since. A failure or error on the running
 * version is a failure. A skipped test says nothing, so it counts as not run, as does a stored scenario that has
 * never run (outcome "notrun", from the catalog).
 */
export function resultStatus(row: Pick<Evidence, "outcome" | "on_live_version">): Status {
  if (row.outcome === "skipped" || row.outcome === "notrun") return "notrun";
  if (!row.on_live_version) return "stale";
  return row.outcome === "passed" ? "passed" : "failed";
}

/** The suite behind a piece of evidence: the same test of the same service or screen. */
export const suiteOf = (suites: Suite[], row: Pick<Evidence, "service" | "subject_kind" | "test" | "kind">): Suite | undefined =>
  suites.find((s) => subjectKey(s) === subjectKey(row) && s.test === row.test && s.kind === row.kind);

const PAST_MARKS: Record<string, string> = { passed: "✓", failed: "✗", error: "✗", skipped: "·" };

/** "#18 ✗ #17 ✓ #15 ✓": the recent runs of a test, as given (newest first). */
export const historyLine = (history: Past[]): string => history.map((h) => `#${h.run_id} ${PAST_MARKS[h.outcome] ?? "?"}`).join(" ");

/**
 * The steps that did not pass, with what they said. A skipped step comes after a failure and is not one. A blocked step
 * (a browser run is read only, so a step that would write is not run) did not pass: it proves nothing.
 */
export const failingSteps = (steps: Step[] | null): Step[] =>
  (steps ?? []).filter((s) => s.outcome === "failed" || s.outcome === "error" || s.outcome === "blocked");

/** A test seen by service or screen: its status by the same rule as a code's. */
export type SuiteGroup = {
  service: string;
  subject_kind: SubjectKind;
  live_version: number | null;
  status: Status;
  tests: { suite: Suite; status: Status }[];
};

/** Services and screens (services first), then tests (name, then kind), each with its status; a group shows the worst of its tests. */
export function groupSuites(suites: Suite[]): SuiteGroup[] {
  const groups = new Map<string, SuiteGroup>();
  const sorted = [...suites].sort(
    (a, b) => subjectKind(a).localeCompare(subjectKind(b)) * -1 || a.service.localeCompare(b.service) || a.test.localeCompare(b.test) || a.kind.localeCompare(b.kind),
  );
  for (const suite of sorted) {
    const status = resultStatus(suite);
    const group = groups.get(subjectKey(suite)) ?? { service: suite.service, subject_kind: subjectKind(suite), live_version: suite.live_version, status, tests: [] };
    group.tests.push({ suite, status });
    group.status = worse(group.status, status);
    groups.set(subjectKey(suite), group);
  }
  return [...groups.values()];
}

/**
 * Narrows the tests the way the requirement filters narrow the tree. A test belongs to the codes it names (a failed
 * test names none, so it is seen only when no module, release or priority is set). Text also matches the service,
 * the test name and the codes it names. `codes` are the requirement and criterion codes that are kept.
 */
export function filterSuites(suites: Suite[], kept: Set<string>, filters: Filters & { status?: Status | null }): Suite[] {
  const text = filters.text?.trim().toLowerCase();
  const attributesSet = !!(filters.module || filters.release || filters.priority);
  return suites.filter((s) => {
    const named = s.proves.some((c) => kept.has(c));
    const own = !!text && [s.service, s.test, ...s.proves].some((x) => x.toLowerCase().includes(text));
    if (attributesSet && !named) return false;
    if (text && !own && !named) return false;
    return !filters.status || resultStatus(s) === filters.status;
  });
}

export type FailureGroup = { name: string; tests: Suite[] };

/**
 * The failing tests that name no requirement, as their own list: one group for each service and one for all screens
 * (a screen has only a few tests each), the largest first. Text matches the service or screen, the test or its message.
 */
export function groupFailures(data: Pick<Coverage, "unattributed" | "suites">, text = ""): FailureGroup[] {
  const wanted = text.trim().toLowerCase();
  const groups = new Map<string, Suite[]>();
  for (const row of data.unattributed) {
    if (wanted && ![row.service, row.test, row.message ?? ""].some((x) => x.toLowerCase().includes(wanted))) continue;
    const name = subjectKind(row) === "screen" ? "screens" : row.service;
    const suite = suiteOf(data.suites, row) ?? { ...row, duration_ms: 0, proves: [], steps: null, history: [] };
    groups.set(name, [...(groups.get(name) ?? []), suite]);
  }
  return [...groups]
    .map(([name, tests]) => ({ name, tests: tests.sort((a, b) => a.service.localeCompare(b.service) || a.test.localeCompare(b.test)) }))
    .sort((a, b) => b.tests.length - a.tests.length || a.name.localeCompare(b.name));
}

/** The status of a code from the tests that name it: the worst of them, or not covered if none does. */
export function evidenceStatus(rows: Evidence[]): Status {
  return rows.length ? worst(rows.map(resultStatus)) : "uncovered";
}

/** How many different criteria are in each status. */
export type Counts = Record<Exclude<Status, "nocriteria">, number>;
const noCounts = (): Counts => ({ failed: 0, stale: 0, notrun: 0, uncovered: 0, passed: 0 });

export type Node = {
  id: string;
  kind: "module" | "requirement" | "criterion" | "orphans";
  /** A requirement or criterion code; absent for a module. */
  code?: string;
  name: string;
  status: Status;
  /** Criteria under this node, each counted once, by their own status. */
  counts: Counts;
  /** Requirements under this node that have no active criteria, whether or not a test names them directly. */
  withoutCriteria: number;
  /** The tests that name this node's own code. */
  tests: Evidence[];
  children: Node[];
};

const count = (statuses: Map<string, Status>): Counts => {
  const counts = noCounts();
  for (const status of statuses.values()) if (status !== "nocriteria") counts[status]++;
  return counts;
};

/** Collects the criteria and the requirements-without-criteria under a node, so a code seen twice counts once. */
type Seen = { criteria: Map<string, Status>; bare: Set<string> };
const seenBy = (children: { seen: Seen }[]): Seen => {
  const criteria = new Map<string, Status>();
  const bare = new Set<string>();
  for (const child of children) {
    child.seen.criteria.forEach((status, code) => criteria.set(code, status));
    child.seen.bare.forEach((code) => bare.add(code));
  }
  return { criteria, bare };
};

type Built = { node: Node; seen: Seen };

/** A node from its parts. Without a status of its own it takes the worst of its children. */
const finish = (node: Omit<Node, "counts" | "withoutCriteria" | "status"> & { status?: Status }, seen: Seen): Built => {
  return {
    node: {
      ...node,
      status: node.status ?? worst(node.children.map((child) => child.status)),
      counts: count(seen.criteria),
      withoutCriteria: seen.bare.size,
    },
    seen,
  };
};

/**
 * Module, sub-module, requirement, criterion. Requirements and criteria are taken as given, so filters (module,
 * release, priority) are applied by the caller before this. A criterion that verifies several requirements appears
 * under each and is counted once in a roll-up. Criteria that verify nothing active go under "Not attached".
 */
export function buildCoverage(data: Coverage): Node[] {
  const byCode = new Map<string, Evidence[]>();
  for (const row of [...data.evidence, ...notRunEvidence(data)]) byCode.set(row.code, [...(byCode.get(row.code) ?? []), row]);
  const testsOf = (code: string) => byCode.get(code) ?? [];

  const criterionStatus = new Map<string, Status>(data.criteria.map((c) => [c.code, evidenceStatus(testsOf(c.code))]));
  const criteriaOf = new Map<string, Criterion[]>();
  const attached = new Set<string>();
  const wanted = new Set(data.requirements.map((r) => r.code));
  for (const criterion of data.criteria) {
    for (const code of criterion.verifies.filter((c) => wanted.has(c))) {
      criteriaOf.set(code, [...(criteriaOf.get(code) ?? []), criterion]);
      attached.add(criterion.code);
    }
  }

  const criterionNode = (criterion: Criterion, path: string) => {
    const status = criterionStatus.get(criterion.code)!;
    const seen: Seen = { criteria: new Map([[criterion.code, status]]), bare: new Set() };
    return finish(
      { id: `${path}/${criterion.code}`, kind: "criterion", code: criterion.code, name: criterion.title, tests: testsOf(criterion.code), children: [], status },
      seen,
    );
  };

  const requirementNode = (requirement: Requirement, path: string): Built => {
    const id = `${path}/${requirement.code}`;
    const direct = testsOf(requirement.code);
    const criteria = (criteriaOf.get(requirement.code) ?? []).map((c) => criterionNode(c, id));
    const seen = seenBy(criteria);
    // With no criteria, only a test that names the requirement itself can say anything. Without one it is a gap of
    // another kind: nobody has said what to test, and its status is "no criteria". A requirement with no criteria
    // is counted as lacking them either way (the design's "FR w/o AC"); only the status mark depends on a direct test.
    const own: Status | null = direct.length ? evidenceStatus(direct) : null;
    if (!criteria.length) seen.bare.add(requirement.code);
    const status = criteria.length || own ? worst([...(own ? [own] : []), ...criteria.map((c) => c.node.status)]) : "nocriteria";
    return finish(
      { id, kind: "requirement", code: requirement.code, name: requirement.title, tests: direct, children: criteria.map((c) => c.node), status },
      seen,
    );
  };

  const modules = new Map<string, { name: string; parent: string | null }>();
  for (const r of data.requirements) if (r.module) modules.set(r.module, { name: r.module_name ?? r.module, parent: r.module_parent });
  // A parent module that has no requirement of its own is still known from its children.
  for (const [code, m] of [...modules]) if (m.parent && !modules.has(m.parent)) modules.set(m.parent, { name: m.parent, parent: null });

  const moduleNode = (code: string, path: string): Built => {
    const id = `${path}/m:${code}`;
    const subs = [...modules].filter(([, m]) => m.parent === code).sort(([a], [b]) => a.localeCompare(b, undefined, { numeric: true })).map(([c]) => moduleNode(c, id));
    const own = data.requirements.filter((r) => r.module === code).sort(compare).map((r) => requirementNode(r, id));
    const children = [...subs, ...own];
    return finish({ id, kind: "module", name: modules.get(code)!.name, tests: [], children: children.map((c) => c.node) }, seenBy(children));
  };

  const roots = [...modules].filter(([, m]) => !m.parent).sort(([a], [b]) => a.localeCompare(b, undefined, { numeric: true })).map(([c]) => moduleNode(c, ""));
  const loose = data.requirements.filter((r) => !r.module).sort(compare).map((r) => requirementNode(r, "/none"));
  if (loose.length) {
    roots.push(finish({ id: "/none", kind: "module", name: "No module", tests: [], children: loose.map((c) => c.node) }, seenBy(loose)));
  }

  // Criteria that verify no active requirement: still part of the picture.
  const orphans = data.criteria.filter((c) => !attached.has(c.code)).map((c) => criterionNode(c, "/orphans"));
  if (orphans.length) {
    roots.push(finish({ id: "/orphans", kind: "orphans", name: "Not attached to a requirement", tests: [], children: orphans.map((c) => c.node) }, seenBy(orphans)));
  }
  return roots.map((r) => r.node);
}

const compare = (a: { code: string }, b: { code: string }) => a.code.localeCompare(b.code, undefined, { numeric: true });

export type Summary = {
  criteria: number;
  /** Criteria that at least one test names, with any result. */
  covered: number;
  passed: number;
  failed: number;
  stale: number;
  notrun: number;
  uncovered: number;
  /** Whole percent of criteria covered, and of covered criteria that passed. Null when there is nothing to divide. */
  coveredPct: number | null;
  passRate: number | null;
  /** Requirements with no active criteria (a direct test does not change this), out of all requirements. */
  withoutCriteria: number;
  requirements: number;
};

/** The tiles at the top of the page. */
export function summarize(data: Coverage): Summary {
  const roots = buildCoverage(data);
  const seen = seenBy(roots.map((node) => ({ seen: collect(node) })));
  const counts = count(seen.criteria);
  const total = seen.criteria.size;
  const covered = counts.passed + counts.failed + counts.stale;
  const pct = (a: number, b: number) => (b ? Math.round((a / b) * 100) : null);
  return {
    criteria: total,
    covered,
    ...counts,
    coveredPct: pct(covered, total),
    passRate: pct(counts.passed, covered),
    withoutCriteria: seen.bare.size,
    requirements: data.requirements.length,
  };
}

const collect = (node: Node): Seen => {
  const criteria = new Map<string, Status>();
  const bare = new Set<string>();
  const walk = (n: Node) => {
    if (n.kind === "criterion" && n.code) criteria.set(n.code, n.status);
    // A requirement node's own count is 1 exactly when it has no criteria under it.
    if (n.kind === "requirement" && n.code && n.withoutCriteria > 0) bare.add(n.code);
    n.children.forEach(walk);
  };
  walk(node);
  return { criteria, bare };
};

/** Keeps the nodes whose own status is wanted, with the parents above them. */
export function filterByStatus(nodes: Node[], wanted: Set<Status>): Node[] {
  return nodes.flatMap((node) => {
    const children = filterByStatus(node.children, wanted);
    const self = node.kind !== "module" && node.kind !== "orphans" && wanted.has(node.status);
    return self || children.length ? [{ ...node, children }] : [];
  });
}

export type Filters = { module?: string; release?: string; priority?: string; text?: string };

/**
 * Narrows the data before the tree is built. Module, release and priority belong to the requirement; a criterion
 * follows the requirement it verifies. Module "SHARED" means no module, "none" for release and priority means not
 * set (as on the Tracker). Text matches the code or title of a requirement or criterion. Criteria that verify
 * nothing active have no module, release or priority, so they stay only when none of those three is set.
 */
export function filterCoverage(data: Coverage, filters: Filters): Coverage {
  const text = filters.text?.trim().toLowerCase();
  const matches = (x: Tagged) => !text || x.code.toLowerCase().includes(text) || x.title.toLowerCase().includes(text);
  const attributes = (r: Requirement) =>
    (!filters.module || (filters.module === "SHARED" ? !r.module : r.module === filters.module || r.module_parent === filters.module)) &&
    (!filters.release || (filters.release === "none" ? !r.release : r.release === filters.release)) &&
    (!filters.priority || (filters.priority === "none" ? !r.priority : r.priority === filters.priority));
  const attributesSet = !!(filters.module || filters.release || filters.priority);

  const everyone = new Set(data.requirements.map((r) => r.code));
  const byAttributes = new Map(data.requirements.filter(attributes).map((r) => [r.code, r]));
  const criteriaOf = (code: string) => data.criteria.filter((c) => c.verifies.includes(code));

  const requirements = data.requirements.filter((r) => byAttributes.has(r.code) && (matches(r) || criteriaOf(r.code).some(matches)));
  const kept = new Map(requirements.map((r) => [r.code, r]));
  const criteria = data.criteria.filter((c) => {
    const verified = c.verifies.filter((code) => everyone.has(code));
    if (!verified.length) return !attributesSet && matches(c);
    return verified.some((code) => kept.has(code) && (matches(c) || matches(kept.get(code)!)));
  });
  const codes = new Set([...criteria, ...requirements].map((x) => x.code));
  return { ...data, criteria, requirements, evidence: data.evidence.filter((e) => codes.has(e.code)) };
}
