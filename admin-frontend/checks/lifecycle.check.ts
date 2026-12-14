// Checks the stages of src/lifecycle.ts. A plain program, like coverage.check.ts:
//   node admin-frontend/checks/lifecycle.check.ts
import { attention, groupRows, lensCodes, lifecycle, percent, requirementsHref, tally } from "../src/lifecycle.ts";
import type { Coverage, Evidence } from "../src/coverage.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const item = (code: string, module: string | null, status = "agreed", type = "functional_requirement", release: string | null = null) =>
  ({ code, type, title: code, status, version: 1, needs_review: false, review_reason: "", module, priority: null, release });
const tag = (code: string, module: string | null) => ({ code, title: code, module, module_name: module, module_parent: null, release: null, priority: null });
const ev = (code: string, outcome: string, live = true): Evidence => ({
  code, service: "svc", test: `t-${code}`, kind: "scenario", outcome, proof: outcome === "passed", message: null, run_id: 1,
  run_at: "2026-12-12", run_source: "manual", run_version: 2, live_version: 2, on_live_version: live,
});

// FR-1: agreed, complete, criterion passes        -> defined built tested live
// FR-2: agreed, in progress, criterion fails      -> defined built
// FR-3: agreed, nothing built, no criteria        -> defined
// FR-4: draft, outdated, criterion stale          -> built
// FR-5: dropped                                   -> left out
// BR-1: a business requirement                    -> left out
const items = [item("FR-1", "A"), item("FR-2", "A"), item("FR-3", "B"), item("FR-4", null, "draft"), item("FR-5", "A", "dropped"), item("BR-1", "A", "agreed", "business_requirement")];
const progress = [
  { code: "FR-1", progress: "complete", links: 2 }, { code: "FR-2", progress: "in progress", links: 1 },
  { code: "FR-3", progress: "not started", links: 0 }, { code: "FR-4", progress: "outdated", links: 1 },
];
const coverage: Coverage = {
  requirements: [tag("FR-1", "A"), tag("FR-2", "A"), tag("FR-3", "B"), tag("FR-4", null)],
  criteria: [
    { ...tag("AC-1", null), verifies: ["FR-1"] }, { ...tag("AC-2", null), verifies: ["FR-2"] }, { ...tag("AC-4", null), verifies: ["FR-4"] },
  ],
  evidence: [ev("AC-1", "passed"), ev("AC-2", "failed"), ev("AC-4", "passed", false)],
  unattributed: [], suites: [], services: [{ name: "svc", live_version: 2 }],
};
const rows = lifecycle(items, progress, coverage);
const flags = (code: string) => { const r = rows.find((x) => x.item.code === code)!; return [r.defined, r.built, r.tested, r.live].map(Number).join(""); };

same(rows.map((r) => r.item.code), ["FR-1", "FR-2", "FR-3", "FR-4"], "only built types that are not dropped");
same(flags("FR-1"), "1111", "complete, passing");
same(flags("FR-2"), "1100", "linked, failing");
same(flags("FR-3"), "1000", "agreed, nothing built");
same(flags("FR-4"), "0100", "draft, outdated, stale");
same(rows.find((r) => r.item.code === "FR-3")!.test, "nocriteria", "no criteria, no test");
same(tally(rows), { total: 4, defined: 3, built: 3, tested: 1, live: 1 }, "tally");
same(percent(1, 4), 25, "percent");
same(percent(0, 0), 0, "percent of nothing");

same([...lensCodes(rows, "failing")], ["FR-2"], "failing lens");
same([...lensCodes(rows, "stale")], ["FR-4"], "stale lens");
same([...lensCodes(rows, "outdated")], ["FR-4"], "outdated lens");
same([...lensCodes(rows, "no-built")], ["FR-3"], "agreed, not built");
same([...lensCodes(rows, "no-tested")].sort(), ["FR-2", "FR-4"], "built, not tested");
same([...lensCodes(rows, "no-live")].sort(), ["FR-2", "FR-4"], "built, not live");
same([...lensCodes(rows, "nocriteria")], ["FR-3"], "without criteria");
same(lensCodes(rows, "nonsense").size, 4, "an unknown lens keeps everything");

const modules = [
  { code: "A", name: "Alpha", parent: null, requirements: 2 },
  { code: "A1", name: "Sub", parent: "A", requirements: 0 },
  { code: "B", name: "Beta", parent: null, requirements: 1 },
];
const groups = groupRows(rows, "module", modules, []);
same(groups.map((g) => [g.name, g.depth, g.rows.length]), [["Alpha", 0, 2], ["Beta", 0, 1], ["No module", 0, 1]], "modules, empty ones left out");
same(groups[0].href("tested"), "#requirements?module=A&lens=tested", "module link");
same(groupRows(rows, "release", [], [{ code: "R1", name: "First", position: 1, requirements: 0 }]).map((g) => [g.key, g.rows.length]), [["none", 4]], "releases, empty ones left out");
same(requirementsHref({}), "#requirements", "plain address");

const services = [{ name: "journal", liveVersion: 3, draftDiffers: true }, { name: "ledger", liveVersion: null, draftDiffers: false, problem: "x" }];
same(attention(rows, services).map((a) => [a.key, a.count]), [["failing", 1], ["problem", 1], ["stale", 1], ["outdated", 1], ["drafts", 1], ["nocriteria", 1], ["no-built", 1]], "attention");
same(attention([], []).length, 0, "nothing to look at");

// A screen's passing scenario on its live version proves the requirement it names, like a service test: the
// requirement is tested, and so on its way to live. On an older version it is stale; a blocked scenario proves nothing.
const screenEv = (code: string, outcome: string, live = true): Evidence => ({ ...ev(code, outcome, live), service: "journal-list", subject_kind: "screen", run_source: "deploy" });
const screenCoverage: Coverage = {
  requirements: [tag("FR-1", "A"), tag("FR-2", "A"), tag("FR-3", "A")],
  criteria: [
    { ...tag("AC-1", null), verifies: ["FR-1"] }, { ...tag("AC-2", null), verifies: ["FR-2"] }, { ...tag("AC-3", null), verifies: ["FR-3"] },
  ],
  evidence: [screenEv("AC-1", "passed"), screenEv("AC-2", "passed", false), screenEv("AC-3", "skipped")],
  unattributed: [], suites: [], services: [], screens: [{ name: "journal-list", live_version: 1 }],
};
const screenRows = lifecycle(items.slice(0, 3), progress.slice(0, 3), screenCoverage);
const screenFlags = (code: string) => { const r = screenRows.find((x) => x.item.code === code)!; return [r.defined, r.built, r.tested, r.live].map(Number).join(""); };
same(screenFlags("FR-1"), "1111", "a passing screen scenario on the live version: tested");
same(screenRows.find((r) => r.item.code === "FR-2")!.test, "stale", "on an older version: stale, not tested");
same(screenFlags("FR-3"), "1000", "a blocked scenario (stored as skipped) proves nothing");
same(screenRows.find((r) => r.item.code === "FR-3")!.test, "notrun", "and shows as not run");
// Stored screen scenarios that never ran make their requirement "not run".
const neverRan: Coverage = { ...screenCoverage, evidence: [], suites: [], catalog: [{ service: "journal-list", subject_kind: "screen", test: "s", kind: "scenario", file: "tests/s.json", proves: ["AC-1"], live_version: 1 }] };
same(lifecycle(items.slice(0, 1), progress.slice(0, 1), neverRan)[0].test, "notrun", "a stored screen scenario with no result is not run");
same([...lensCodes(screenRows, "stale")], ["FR-2"], "the stale lens finds a requirement whose screen scenario ran on an older version");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
