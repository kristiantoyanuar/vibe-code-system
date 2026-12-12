// Checks the status rules and roll-ups of src/coverage.ts. A plain program, like the backend's *Check.java:
//   node admin-frontend/checks/coverage.check.ts      (Node 22.18 or later runs TypeScript as it is)
import {
  buildCoverage, evidenceStatus, filterByStatus, filterCoverage, resultStatus, summarize, worst,
  type Coverage, type Criterion, type Evidence, type Node, type Requirement, type Status,
} from "../src/coverage.ts";

let checked = 0;
let failed = 0;
const check = (ok: boolean, what: string) => {
  checked++;
  if (!ok) {
    failed++;
    console.log(`FAILED ${what}`);
  }
};
const same = (actual: unknown, expected: unknown, what: string) =>
  check(JSON.stringify(actual) === JSON.stringify(expected), `${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);

const tag = (code: string, module: string | null, extra: object = {}) => ({
  code, title: `title ${code}`, module, module_name: module && `Module ${module}`, module_parent: null,
  release: null, priority: null, ...extra,
});
const fr = (code: string, module: string | null, extra: object = {}): Requirement => tag(code, module, extra);
const ac = (code: string, verifies: string[]): Criterion => ({ ...tag(code, null), verifies });
const ev = (code: string, outcome: string, live = true, test = `t-${code}-${outcome}`): Evidence => ({
  code, service: "svc", test, kind: "scenario", outcome, proof: outcome === "passed", message: null, run_id: 1,
  run_at: "2026-12-11", run_version: live ? 2 : 1, live_version: 2, on_live_version: live,
});

// ---- one result
same(resultStatus(ev("X", "passed")), "passed", "a pass on the running version");
same(resultStatus(ev("X", "passed", false)), "stale", "a pass on an older version is stale");
same(resultStatus(ev("X", "failed")), "failed", "a failure on the running version");
same(resultStatus(ev("X", "error")), "failed", "an error is a failure");
same(resultStatus(ev("X", "failed", false)), "stale", "a failure on an older version is stale");
same(resultStatus(ev("X", "skipped")), "notrun", "a skipped test says nothing");
same(resultStatus({ outcome: "passed", on_live_version: false }), "stale", "a draft run matches no deployed version");

// ---- several results for one code
same(evidenceStatus([]), "uncovered", "no test names it");
same(evidenceStatus([ev("X", "passed"), ev("X", "failed")]), "failed", "one failure spoils the passes");
same(evidenceStatus([ev("X", "passed"), ev("X", "passed", false)]), "stale", "stale beats passed");
same(evidenceStatus([ev("X", "passed"), ev("X", "passed")]), "passed", "all pass");
same(worst(["passed", "uncovered", "stale"]), "stale", "worst of");
same(worst([]), "uncovered", "worst of nothing");

// ---- the tree
//   Module A: FR-1 (AC-1 passed, AC-2 failed, AC-3 not covered, AC-4 stale), FR-2 (no criteria),
//             FR-3 (no criteria, a test names it directly and passes), sub-module A1: FR-4 (AC-5 passed)
//   No module: FR-5 (AC-6, which also verifies FR-4: counted once)
//   AC-7 verifies nothing active; AC-8 verifies a dropped requirement, so it is not attached either
const data: Coverage = {
  requirements: [
    fr("FR-1", "A"), fr("FR-2", "A"), fr("FR-3", "A"),
    fr("FR-4", "A1", { module_parent: "A", module_name: "Sub" }), fr("FR-5", null),
  ],
  criteria: [
    ac("AC-1", ["FR-1"]), ac("AC-2", ["FR-1"]), ac("AC-3", ["FR-1"]), ac("AC-4", ["FR-1"]),
    ac("AC-5", ["FR-4"]), ac("AC-6", ["FR-5", "FR-4"]), ac("AC-7", []), ac("AC-8", ["FR-99"]),
  ],
  evidence: [
    ev("AC-1", "passed"), ev("AC-2", "failed"), ev("AC-4", "passed", false),
    ev("AC-5", "passed"), ev("AC-6", "passed"), ev("FR-3", "passed"),
  ],
  unattributed: [],
  services: [{ name: "svc", live_version: 2 }],
};
const roots = buildCoverage(data);
const find = (nodes: Node[], id: string): Node | undefined =>
  nodes.flatMap((n) => [n, ...(find(n.children, id) ? [find(n.children, id)!] : [])]).find((n) => n.code === id || n.name === id);
const node = (id: string) => find(roots, id)!;

same(roots.map((r) => r.name), ["Module A", "No module", "Not attached to a requirement"], "the top of the tree");
same(node("AC-1").status, "passed", "AC passed");
same(node("AC-2").status, "failed", "AC failed");
same(node("AC-3").status, "uncovered", "AC not covered");
same(node("AC-4").status, "stale", "AC stale");
same(node("FR-1").status, "failed", "a requirement takes its worst criterion");
same(node("FR-1").counts, { failed: 1, stale: 1, notrun: 0, uncovered: 1, passed: 1 }, "a requirement counts its criteria");
same(node("FR-2").status, "nocriteria", "no criteria and no test");
same(node("FR-2").withoutCriteria, 1, "a requirement with no criteria is counted");
same(node("FR-3").status, "passed", "no criteria, but a test names it and passes");
same(node("FR-3").withoutCriteria, 0, "a directly tested requirement is not a gap");
same(node("FR-3").tests.length, 1, "the direct test is kept for the detail pane");
same(node("Module A").status, "failed", "a module takes its worst");
// Under A: AC-1..AC-4, then the sub-module's AC-5 and AC-6; FR-2 is bare.
same(node("Module A").counts, { failed: 1, stale: 1, notrun: 0, uncovered: 1, passed: 3 }, "a module counts criteria under its sub-modules");
same(node("Module A").withoutCriteria, 1, "a module counts the bare requirements under it");
same(node("Sub").status, "passed", "a sub-module");
same(node("No module").counts.passed, 1, "criteria of requirements without a module");
// AC-6 verifies FR-5 and FR-4: it appears under both and the root counts it once.
same(roots.flatMap((r) => JSON.stringify(r).match(/"AC-6"/g) ?? []).length >= 2, true, "a criterion appears under each requirement it verifies");
same(node("Not attached to a requirement").children.map((c) => c.code), ["AC-7", "AC-8"], "criteria that verify nothing active");
same(node("Not attached to a requirement").status, "uncovered", "unattached criteria without tests");

// ---- the tiles
const total = summarize(data);
same(total.criteria, 8, "criteria, each once");
same(total.passed, 3, "passed: AC-1, AC-5, AC-6");
same(total.failed, 1, "failed");
same(total.stale, 1, "stale");
same(total.uncovered, 3, "not covered: AC-3, AC-7, AC-8");
same(total.covered, 5, "covered = named by a test, whatever the result");
same(total.coveredPct, 63, "5 of 8 criteria covered");
same(total.passRate, 60, "3 of 5 covered criteria passed");
same(total.withoutCriteria, 1, "FR-2 only");
same(total.requirements, 5, "requirements");
same(summarize({ ...data, criteria: [], requirements: [], evidence: [] }).coveredPct, null, "nothing to divide");

// ---- the status filter
const onlyFailed = filterByStatus(roots, new Set<Status>(["failed"]));
same(onlyFailed.map((r) => r.name), ["Module A"], "only what is failed, with its parents");
same(find(onlyFailed, "AC-1"), undefined, "passed siblings are left out");
check(find(onlyFailed, "AC-2") !== undefined, "the failed criterion is kept");
same(filterByStatus(roots, new Set<Status>(["nocriteria"])).length, 1, "requirements without criteria can be listed");

// ---- the filters (before the tree is built)
const withMeta: Coverage = {
  ...data,
  requirements: data.requirements.map((r) => (r.code === "FR-1" ? { ...r, release: "R1", priority: "must" } : r)),
};
const codesOf = (c: Coverage) => [c.requirements.map((r) => r.code), c.criteria.map((a) => a.code)];
same(codesOf(filterCoverage(withMeta, {})), codesOf(withMeta), "no filter keeps everything");
same(codesOf(filterCoverage(withMeta, { module: "A" })),
  [["FR-1", "FR-2", "FR-3", "FR-4"], ["AC-1", "AC-2", "AC-3", "AC-4", "AC-5", "AC-6"]], "a module includes its sub-modules and its criteria; unattached criteria go");
same(codesOf(filterCoverage(withMeta, { module: "A1" })), [["FR-4"], ["AC-5", "AC-6"]], "a sub-module; a shared criterion follows");
same(codesOf(filterCoverage(withMeta, { module: "SHARED" })), [["FR-5"], ["AC-6"]], "requirements without a module");
same(codesOf(filterCoverage(withMeta, { release: "R1" })), [["FR-1"], ["AC-1", "AC-2", "AC-3", "AC-4"]], "a release");
same(codesOf(filterCoverage(withMeta, { release: "none" }))[0], ["FR-2", "FR-3", "FR-4", "FR-5"], "no release");
same(codesOf(filterCoverage(withMeta, { priority: "must" }))[0], ["FR-1"], "a priority");
same(codesOf(filterCoverage(withMeta, { text: "ac-7" })), [[], ["AC-7"]], "text finds an unattached criterion");
same(codesOf(filterCoverage(withMeta, { text: "ac-2" })), [["FR-1"], ["AC-2"]], "text on a criterion keeps its requirement, not its siblings");
same(codesOf(filterCoverage(withMeta, { text: "fr-3" })), [["FR-3"], []], "text on a requirement");
same(filterCoverage(withMeta, { module: "A" }).evidence.every((e) => !["AC-8", "AC-7"].includes(e.code)), true, "evidence follows what is kept");
same(summarize(filterCoverage(withMeta, { release: "R1" })).criteria, 4, "the tiles follow the filter");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
