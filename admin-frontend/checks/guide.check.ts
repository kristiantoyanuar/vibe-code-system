// Checks what counts as documented (src/guideRules.ts). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/guide.check.ts
import { documented, outOfDate, pagesOf, type Guide } from "../src/guideRules.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const page = (code: string, requirements: string[], status: "current" | "out of date") => ({
  code, version: 1, title: code, module: null, position: 1, updated_at: "", status, changed: status === "current" ? [] : requirements,
  requirements: Object.fromEntries(requirements.map((r) => [r, 1])),
});
const guide: Guide = { pages: [page("a", ["FR-1"], "current"), page("b", ["FR-2", "FR-1"], "out of date")], missing: [] };

same([...documented(guide)], ["FR-1"], "only a current page documents");
same(pagesOf(guide, "FR-1").map((p) => p.code), ["a", "b"], "the pages that name a requirement");
same(outOfDate(guide).map((p) => p.code), ["b"], "out of date");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
