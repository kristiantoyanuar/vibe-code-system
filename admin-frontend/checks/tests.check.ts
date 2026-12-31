// Checks the narrowing of test cases (src/testRules.ts). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/tests.check.ts
import { filterCases, type TestCase } from "../src/testRules.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const tag = (code: string, module: string | null, release: string | null) =>
  ({ code, title: code, module, module_name: module, module_parent: module === "GL" ? "FIN" : null, release, priority: null });
const data = { requirements: [tag("FR-1", "GL", "R1"), tag("FR-2", null, null)], criteria: [{ ...tag("AC-1", null, null), verifies: ["FR-1"] }] };
const one = (name: string, proves: string[], status: TestCase["status"] = "passed", kind: TestCase["kind"] = "scenario"): TestCase => ({
  id: 1, subject_kind: "service", subject: "journal", kind, locator: name, name, revision: 1, proves, status, live_version: 1,
  run_id: null, run_at: null, source: null, outcome: null, message: null,
});
const cases = [one("approve", ["AC-1"]), one("direct", ["FR-2"], "failed", "java"), one("unnamed", [], "notrun")];
const names = (filter: Parameters<typeof filterCases>[2]) => filterCases(cases, data, filter).map((c) => c.name);

same(names({}), ["approve", "direct", "unnamed"], "nothing set");
same(names({ release: "R1" }), ["approve"], "a criterion follows the requirement it verifies");
same(names({ module: "FIN" }), ["approve"], "a parent module counts what is under it");
same(names({ module: "SHARED" }), ["direct"], "no module");
same(names({ code: "FR-1" }), ["approve"], "a requirement's cases include those of its criteria");
same(names({ status: "notrun" }), ["unnamed"], "status");
same(names({ kind: "java" }), ["direct"], "kind");
same(names({ text: "ac-1" }), ["approve"], "text matches a code");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
