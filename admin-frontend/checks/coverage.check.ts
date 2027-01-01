// Checks the status rules and roll-ups of src/coverage.ts. A plain program, like the backend's *Check.java:
//   node admin-frontend/checks/coverage.check.ts      (Node 22.18 or later runs TypeScript as it is)
import {
  allSuites, buildCoverage, evidenceStatus, failingSteps, filterByStatus, filterCoverage, filterSuites, groupFailures, groupSuites, historyLine, resultStatus,
  notRunEvidence, notRunSuites, suiteOf, summarize, worst,
  type CatalogEntry, type Coverage, type Criterion, type Evidence, type Node, type Requirement, type Status, type Suite,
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
  run_at: "2026-12-11", run_source: "manual", run_version: live ? 2 : 1, live_version: 2, on_live_version: live,
});

// ---- one result
same(resultStatus(ev("X", "passed")), "passed", "a pass on the running version");
same(resultStatus(ev("X", "passed", false)), "stale", "a pass on an older version is stale");
same(resultStatus(ev("X", "failed")), "failed", "a failure on the running version");
same(resultStatus(ev("X", "error")), "failed", "an error is a failure");
same(resultStatus(ev("X", "failed", false)), "stale", "a failure on an older version is stale");
same(resultStatus(ev("X", "skipped")), "notrun", "a skipped test says nothing");
same(resultStatus({ outcome: "passed", on_live_version: false }), "stale", "a draft run matches no deployed version");
same(resultStatus({ outcome: "notrun", on_live_version: false }), "notrun", "a stored scenario that never ran");
// A gate run has no version of its own (it ran before the switch); the server marks it live by the files' fingerprint,
// so the rule only reads on_live_version.
same(resultStatus({ ...ev("X", "passed"), run_version: null, run_source: "deploy" }), "passed", "a gate run on the live files is a pass");
same(resultStatus({ ...ev("X", "passed", false), run_version: null }), "stale", "a draft that differs from live is stale");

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
  suites: [],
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
same(node("FR-3").withoutCriteria, 1, "a directly tested requirement without criteria is still counted");
same(node("FR-1").withoutCriteria, 0, "a requirement with criteria is not counted");
same(node("FR-3").tests.length, 1, "the direct test is kept for the detail pane");
same(node("Module A").status, "failed", "a module takes its worst");
// Under A: AC-1..AC-4, then the sub-module's AC-5 and AC-6; FR-2 is bare.
same(node("Module A").counts, { failed: 1, stale: 1, notrun: 0, uncovered: 1, passed: 3 }, "a module counts criteria under its sub-modules");
same(node("Module A").withoutCriteria, 2, "a module counts the requirements without criteria under it (FR-2 untested, FR-3 tested)");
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
same(total.withoutCriteria, 2, "FR-2 (no test) and FR-3 (direct test): both lack criteria");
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

// ---- by suite
const suite = (service: string, test: string, outcome: string, live: boolean, proves: string[] = [], extra: Partial<Suite> = {}): Suite => ({
  service, test, kind: "scenario", outcome, message: null, run_id: 5, run_at: "2026-12-11", run_source: "deploy", run_version: live ? 2 : 1, live_version: 2,
  on_live_version: live, duration_ms: 3, proves, steps: null, history: [], ...extra,
});
const suites = [
  suite("ledger", "b ok", "passed", true, ["AC-1"]),
  suite("ledger", "a bad", "failed", true, [], { steps: [{ step: 1, outcome: "passed" }, { step: 3, outcome: "failed", failures: ["got 403"] }, { step: 4, outcome: "skipped" }] }),
  suite("billing", "old", "passed", false, ["AC-5"]),
  suite("billing", "skip", "skipped", true),
  suite("ledger", "a bad", "passed", true, ["FR-3"], { kind: "java" }),
];
const groups = groupSuites(suites);
same(groups.map((g) => g.service), ["billing", "ledger"], "services in order");
same(groups[1].tests.map((t) => `${t.suite.test}/${t.suite.kind}`), ["a bad/java", "a bad/scenario", "b ok/scenario"], "tests by name, then kind");
same(groups[1].tests.map((t) => t.status), ["passed", "failed", "passed"], "status of a test: only a pass on the live version passes");
same(groups[1].status, "failed", "a service shows its worst test");
same(groups[0].tests.map((t) => t.status), ["stale", "notrun"], "billing: an old pass is stale, a skipped test is not run");
same(groups[0].status, "stale", "stale ranks above not run");
same(groupSuites([]), [], "no tests, no groups");

same(historyLine([
  { outcome: "failed", run_id: 18, run_at: "", run_version: 2, run_source: "deploy", on_live_version: true },
  { outcome: "passed", run_id: 17, run_at: "", run_version: 2, run_source: "deploy", on_live_version: true },
  { outcome: "skipped", run_id: 15, run_at: "", run_version: 1, run_source: "manual", on_live_version: false },
  { outcome: "error", run_id: 14, run_at: "", run_version: 1, run_source: "manual", on_live_version: false },
]), "#18 ✗ #17 ✓ #15 · #14 ✗", "history keeps the given order (newest first)");
same(historyLine([]), "", "no history");
same(failingSteps(suites[1].steps).map((s) => s.step), [3], "only the failed step, not the skipped one after it");
same(failingSteps(null), [], "a java test has no steps");
same(suiteOf(suites, { service: "ledger", test: "a bad", kind: "java" })?.outcome, "passed", "evidence finds its suite by service, test and kind");
same(suiteOf(suites, { service: "ledger", test: "nope", kind: "java" }), undefined, "no suite for an unknown test");

const kept = new Set(["AC-1", "FR-3"]);
same(filterSuites(suites, kept, {}).length, 5, "no filter keeps all tests");
same(filterSuites(suites, kept, { module: "A" }).map((s) => s.test), ["b ok", "a bad"], "a module keeps tests that name its codes, not a failure that names none");
same(filterSuites(suites, kept, { status: "failed" }).map((s) => s.test), ["a bad"], "status of the test");
same(filterSuites(suites, kept, { status: "stale" }).map((s) => s.service), ["billing"], "stale filter");
same(filterSuites(suites, new Set(), { text: "BILL" }).map((s) => s.test), ["old", "skip"], "text matches the service");
same(filterSuites(suites, new Set(), { text: "ac-5" }).map((s) => s.test), ["old"], "text matches a code it names");

// ---- not run: the catalog of stored scenarios
const entry = (test: string, proves: string[], service = "ledger"): CatalogEntry => ({ service, test, kind: "scenario", file: `tests/${test}.json`, proves, live_version: 2 });
const catalog = [entry("b ok", ["AC-1"]), entry("never ran", ["AC-3", "FR-5"]), entry("also never", ["AC-4"]), entry("fresh", ["AC-3"], "billing")];
// "b ok" has a result already; the others have none.
same(notRunSuites({ suites, catalog }).map((s) => `${s.service}/${s.test}`), ["ledger/never ran", "ledger/also never", "billing/fresh"], "only a scenario without any result is not run");
same(notRunSuites({ suites, catalog: undefined }), [], "no catalog, nothing not run");
same(notRunSuites({ suites, catalog })[0].run_id, null, "a not run test has no run");
same(allSuites({ suites, catalog }).length, suites.length + 3, "tests that ran, then those that did not");
same(groupSuites(allSuites({ suites, catalog })).map((g) => `${g.service}:${g.status}`), ["billing:stale", "ledger:failed"], "not run ranks below stale and failed");
same(groupSuites(notRunSuites({ suites: [], catalog })).map((g) => `${g.service}:${g.status}`), ["billing:notrun", "ledger:notrun"], "a service whose tests never ran is not run");
same(notRunEvidence({ suites, catalog }).map((e) => `${e.code}/${e.test}`), ["AC-3/never ran", "FR-5/never ran", "AC-4/also never", "AC-3/fresh"], "one row for each code it names");
same(notRunEvidence({ suites, catalog }).every((e) => e.proof === false && resultStatus(e) === "notrun"), true, "not run is never proof");

const withCatalog = buildCoverage({ ...data, suites, catalog });
const inTree = (id: string) => find(withCatalog, id)!;
same(inTree("AC-3").status, "notrun", "a criterion named only by a stored scenario that never ran");
same(inTree("AC-4").status, "stale", "stale ranks above not run for a criterion with both");
same(inTree("AC-1").status, "passed", "a catalogued scenario that has a result adds nothing");
same(inTree("FR-5").status, "notrun", "a requirement named directly by a never-run scenario");
same(inTree("FR-1").status, "failed", "a requirement takes its worst criterion");
same(inTree("FR-1").counts, { failed: 1, stale: 1, notrun: 1, uncovered: 0, passed: 1 }, "not run is counted apart from not covered");
const tiles = summarize({ ...data, suites, catalog });
same([tiles.notrun, tiles.uncovered], [1, 2], "the tiles count a not run criterion once");
same(tiles.covered, 5, "not run is not covered by a result");
same(filterByStatus(withCatalog, new Set<Status>(["notrun"])).length > 0, true, "the status filter finds not run");

// ---- screens: browser scenarios are tests of a screen, which may share its name with a service
const screenSuite = (test: string, outcome: string, live: boolean, proves: string[] = [], extra: Partial<Suite> = {}): Suite =>
  suite("ledger", test, outcome, live, proves, { subject_kind: "screen", ...extra });
const mixed = [suite("ledger", "svc test", "passed", true, ["AC-1"]), screenSuite("sees-list", "passed", true, ["AC-2"]), screenSuite("old", "passed", false, ["AC-5"])];
const mixedGroups = groupSuites(mixed);
same(mixedGroups.map((g) => `${g.subject_kind}:${g.service}`), ["service:ledger", "screen:ledger"], "a service and a screen of one name are two groups, services first");
same(mixedGroups[1].status, "stale", "a screen shows the worst of its scenarios");
same(suiteOf(mixed, { service: "ledger", subject_kind: "screen", test: "sees-list", kind: "scenario" })?.subject_kind, "screen", "evidence finds the screen's suite, not the service's");
same(suiteOf(mixed, { service: "ledger", test: "sees-list", kind: "scenario" }), undefined, "an answer without subject_kind is a service");
// A passing scenario on the live version proves what it names, like a service test; one on an older version is stale.
const screenEvidence = (code: string, live: boolean): Evidence => ({ ...ev(code, "passed", live), subject_kind: "screen", service: "journal-list", test: "sees-list" });
same(evidenceStatus([screenEvidence("X", true)]), "passed", "a screen scenario that passed on the live version");
same(evidenceStatus([screenEvidence("X", false)]), "stale", "or on an older version");
same(evidenceStatus([screenEvidence("X", true), ev("X", "failed")]), "failed", "screen and service tests count together");
// A step that was blocked (read only) did not pass; the one after it was not run.
const blockedSteps = [{ step: 1, outcome: "passed" }, { step: 2, outcome: "blocked", what: "click 'Approve'" }, { step: 3, outcome: "skipped" }];
same(failingSteps(blockedSteps).map((s) => s.step), [2], "a blocked step is listed, a skipped one is not");
// Stored screen scenarios with no result are "Not run", apart from a service's scenario of the same name.
const screenCatalog: CatalogEntry[] = [
  { service: "ledger", subject_kind: "screen", test: "sees-list", kind: "scenario", file: "tests/sees-list.json", proves: ["AC-3"], live_version: 1 },
  { service: "ledger", subject_kind: "screen", test: "fresh", kind: "scenario", file: "tests/fresh.json", proves: ["AC-4"], live_version: 1 },
];
same(notRunSuites({ suites: mixed, catalog: screenCatalog }).map((s) => `${s.subject_kind}:${s.service}/${s.test}`), ["screen:ledger/fresh"], "only the screen scenario without a result is not run");
same(notRunEvidence({ suites: [], catalog: screenCatalog }).map((e) => `${e.subject_kind}:${e.code}`), ["screen:AC-3", "screen:AC-4"], "not run evidence keeps its kind");

// ---- the failing tests that name no requirement
const failing = (service: string, test: string, subject_kind: "service" | "screen" = "service") =>
  ({ service, subject_kind, test, kind: "scenario", outcome: "failed", message: test === "b" ? "boom" : null, run_id: 1, run_at: "t",
     run_version: 1, run_source: "manual", live_version: 1, on_live_version: true });
const unlinked = { suites: [], unattributed: [failing("ap", "a"), failing("gl", "c"), failing("gl", "b"), failing("list", "x", "screen"), failing("detail", "y", "screen")] };
same(groupFailures(unlinked).map((g) => `${g.name}:${g.tests.map((t) => t.test)}`), ["gl:b,c", "screens:y,x", "ap:a"], "by service, screens together, largest first");
same(groupFailures(unlinked, "BOOM").map((g) => g.tests.length), [1], "text matches the message");
same(groupFailures(unlinked, "detail").map((g) => g.name), ["screens"], "text matches the screen");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
