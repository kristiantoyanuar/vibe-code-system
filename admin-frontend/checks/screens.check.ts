// Checks the rules of src/screenRules.ts (the admin app's Screens tab). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/screens.check.ts      (Node 22.18 or later runs TypeScript as it is)
import { qualityLink, apisOf, draftChanges, filterScreens, gateOf, previewParameters, testState, suitesOf, type ScreenRow } from "../src/screenRules.ts";
import { testKey, type CatalogEntry, type Suite } from "../src/coverage.ts";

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

const suite = (service: string, kind: "screen" | "service", test: string, outcome: string, live: boolean, run_at: string | null = "2026-12-13T10:00:00Z"): Suite => ({
  service, subject_kind: kind, test, kind: "scenario", outcome, message: null, run_id: run_at ? 5 : null, run_at, run_version: live ? 2 : 1, run_source: "manual",
  live_version: 2, on_live_version: live, duration_ms: 3, proves: [], steps: null, history: [],
});
const row = (name: string, extra: Partial<ScreenRow> = {}): ScreenRow => ({
  name, kind: "table", title: `Title of ${name}`, liveVersion: 2, scenarios: 1, draftDiffers: false, requirements: [], apis: [], menuEntries: [], ...extra,
});

// ---- the test state of a screen is the Quality tab's rule, over the screen's own suites
const cov = {
  suites: [
    suite("journal-list", "screen", "a", "passed", true),
    suite("journal-list", "screen", "b", "passed", false, "2026-12-13T11:00:00Z"),
    suite("journal", "service", "svc", "failed", true),
    suite("journal-detail", "screen", "x", "failed", true),
    suite("journal-form", "screen", "y", "passed", true),
    suite("journal-form", "screen", "removed", "failed", false, "2026-12-13T12:00:00Z"),
    suite("historical", "screen", "removed", "failed", false),
  ],
  catalog: [
    ...[["journal-list", "a"], ["journal-list", "b"], ["journal-detail", "x"], ["journal-form", "y"]].map(([service, test]) =>
      ({ service, subject_kind: "screen", test, kind: "scenario", file: `tests/${test}.json`, proves: [], live_version: 2 })),
    { service: "journal-list", subject_kind: "screen", test: "never", kind: "scenario", file: "tests/never.json", proves: [], live_version: 2 },
    { service: "empty-run", subject_kind: "screen", test: "only-stored", kind: "scenario", file: "tests/only-stored.json", proves: [], live_version: 2 },
  ] as CatalogEntry[],
};
same(suitesOf(cov, "journal-list").map((s) => s.test).sort(), ["a", "b", "never"], "only the screen's scenarios, not a service of the same name, with the stored one that never ran");
same(suitesOf(cov, "journal").length, 0, "a service named like a screen is not a screen's suite");
same(testState(row("journal-list"), cov).status, "stale", "the worst of a pass, a stale pass and a never-run scenario is stale");
same(testState(row("journal-detail"), cov).status, "failed", "a failure on the live version");
same(testState(row("journal-form"), cov).status, "passed", "all pass on the live version");
same(testState(row("journal-form"), cov).lastRunAt, "2026-12-13T10:00:00Z", "a retired scenario cannot set the last-run timestamp");
same(testState(row("historical"), cov).note, "no scenarios", "history alone does not make a live scenario");
same(testState(row("empty-run"), cov).status, "notrun", "a stored scenario that never ran");
same(testState(row("nothing"), cov).status, null, "no scenario at all says nothing");
same(testState(row("nothing"), cov).note, "no scenarios", "and says so");
same(testState(row("journal-detail", { liveVersion: null }), cov).status, null, "a screen that is not live has no live version to be tested on");
same(testState(row("journal-detail", { liveVersion: null }), cov).note, "not deployed", "and says that");
same(testState(row("journal-list"), cov).lastRunAt, "2026-12-13T11:00:00Z", "the last run is the newest of its scenarios");
same(testState(row("empty-run"), cov).lastRunAt, null, "no run, no date");

// ---- the gate of a version
same(gateOf({ testsSkippedReason: "no browser here", gateRunId: null }).kind, "skipped", "a reason means the gate was skipped");
check(gateOf({ testsSkippedReason: "no browser here", gateRunId: null }).text.includes("no browser here"), "the reason is shown");
same(gateOf({ testsSkippedReason: null, gateRunId: 12 }), { kind: "passed", text: "passed (run #12)" }, "a gate run is a pass");
same(gateOf({ testsSkippedReason: null, gateRunId: null }).kind, "none", "no run and no reason: no scenarios");

// ---- the APIs of a page
same(
  apisOf({ kind: "detail", source: { api: "GET /api/s/j/entries/{id}" }, actions: [{ label: "A", api: "POST /api/s/j/approve" }, { label: "B", open: "other" }, { api: "POST /api/s/j/approve" }] }),
  ["GET /api/s/j/entries/{id}", "POST /api/s/j/approve"],
  "source and actions, each once, sorted",
);
same(apisOf({ kind: "form", load: { api: "GET /api/s/j/x" }, submit: { api: "POST /api/s/j/y", open: "z" }, fields: [{ name: "api" }] }), ["GET /api/s/j/x", "POST /api/s/j/y"], "a form's load and submit; a field named api is not one");
same(apisOf({ kind: "table", rowAction: { open: "d", param: "id" } }), [], "a page without APIs");
same(previewParameters({ kind: "detail", source: { api: "GET /api/s/j/{companyId}/{id}/{id}" } }), ["companyId", "id"], "a preview needs each source parameter once");
same(previewParameters({ kind: "form", load: { api: "GET /api/s/j/{id}" }, submit: { api: "POST /api/s/j/{writeId}" } }), ["id"], "a form preview only loads data");
same(previewParameters({ kind: "form", submit: { api: "POST /api/s/j/{id}" } }), [], "a create form has no load parameters");

// ---- the draft against the live version
const page = { kind: "table", title: "T" };
same(draftChanges({ definition: page, scenarios: { a: { n: 1 } } }, { definition: page, scenarios: { a: { n: 1 } } }), [], "an equal draft changes nothing");
const changed = draftChanges({ definition: page, scenarios: { a: { n: 1 }, gone: { n: 0 } } }, { definition: { ...page, title: "U" }, scenarios: { a: { n: 2 }, fresh: { n: 3 } } });
same(changed.map((c) => c.title), ["Page", "tests/a.json", "tests/fresh.json", "tests/gone.json"], "the page, then each changed scenario by name");
same(changed.map((c) => [c.before === null, c.after === null]), [[false, false], [false, false], [true, false], [false, true]], "added has no before, removed has no after");
// Key order in the answer does not matter for the page, as the server parses and writes it the same way; text does.
check(draftChanges({ definition: { a: 1 }, scenarios: {} }, { definition: { a: 1 }, scenarios: {} }).length === 0, "same page, same text");

// ---- the list filters
const rows = [
  row("journal-list", { requirements: ["FR-1"], apis: ["GET /api/s/journal/entries"], menuEntries: ["M-1"] }),
  row("journal-detail", { kind: "detail", draftDiffers: true, requirements: ["FR-2"] }),
  row("journal-form", { kind: "form" }),
  row("nothing", { liveVersion: null, draftDiffers: true }),
];
const state = (r: ScreenRow) => testState(r, cov);
const names = (filters: Parameters<typeof filterScreens>[1]) => filterScreens(rows, filters, state).map((r) => r.name);
same(names({}), ["journal-list", "journal-detail", "journal-form", "nothing"], "no filter keeps all");
same(names({ kind: "form" }), ["journal-form"], "by kind");
same(names({ status: "failed" }), ["journal-detail"], "by test status");
same(names({ status: "stale" }), ["journal-list"], "by test status, stale");
same(names({ status: "none" }), ["nothing"], "none: nothing to run or not live");
same(names({ draft: "1" }), ["journal-detail", "nothing"], "draft differs");
same(names({ text: "fr-2" }), ["journal-detail"], "text matches a requirement code, any case");
same(names({ text: "entries" }), ["journal-list"], "text matches an API");
same(names({ text: "m-1" }), ["journal-list"], "text matches a menu entry");
same(names({ text: "title of nothing" }), ["nothing"], "text matches the title");
same(names({ kind: "table", status: "stale", text: "journal" }), ["journal-list"], "filters combine");

// ---- the link to the Quality tab's row
const s = suite("journal-list", "screen", "a", "passed", true);
same(qualityLink(s), `#quality?view=suite&test=${encodeURIComponent("screen:journal-list|scenario|a")}`, "the by-suite view with the test chosen");
same(decodeURIComponent(qualityLink(s).split("test=")[1]), testKey(s), "the address holds the key the Quality tab compares with");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
