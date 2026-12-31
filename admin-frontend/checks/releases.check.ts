// Checks what blocks a release (src/releaseRules.ts). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/releases.check.ts
import { blockers, openQuestions, summarizeRelease } from "../src/releaseRules.ts";
import type { Row } from "../src/lifecycle.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const item = (code: string, release: string | null, type = "functional_requirement", status = "agreed") =>
  ({ code, type, title: code, status, version: 1, needs_review: false, review_reason: "", module: null, priority: null, release });
const row = (code: string, release: string, over: Partial<Row> = {}): Row => ({
  item: item(code, release), progress: "complete", links: 1, test: "passed", criteria: 1, passing: 1,
  defined: true, built: true, tested: true, live: true, ...over,
});
const blocks = (from: string, to: string, status = "agreed") =>
  ({ from, to, relation: "blocks", condition: "", status, version: 1, needs_review: false, review_reason: "" });

const items = [
  item("FR-1", "R1"), item("FR-2", "R2"),
  item("Q-1", null, "question", "draft"), item("Q-2", null, "question", "agreed"), item("Q-3", null, "question", "draft"),
];
const links = [blocks("Q-1", "FR-1"), blocks("Q-2", "FR-1"), blocks("Q-3", "FR-2"), blocks("Q-1", "FR-2", "dropped")];
same(openQuestions(items, links, "R1").map((q) => [q.code, q.blocks]), [["Q-1", ["FR-1"]]], "answered and other releases are left out");

const r1 = { code: "R1", name: "One", position: 1, requirements: 2 };
const done = summarizeRelease(r1, [row("FR-1", "R1"), row("FR-2", "R2", { test: "failed" })], items, []);
same([done.counts.total, done.ready, blockers(done)], [1, true, []], "all live, nothing open: ready");

const bad = summarizeRelease(r1, [row("FR-1", "R1", { test: "failed", criteria: 0, tested: false, live: false })], items, links);
same(bad.ready, false, "not ready");
same(blockers(bad).map((b) => [b.key, b.count]), [["failing", 1], ["nocriteria", 1], ["no-live", 1], ["questions", 1]], "blockers");
same(blockers(bad)[0].href, "#requirements?release=R1&lens=failing", "a blocker links to its requirements");
same(summarizeRelease(r1, [], items, []).ready, false, "an empty release is not ready");

same(summarizeRelease(r1, [row("FR-1", "R1")], items, []).undocumented, ["FR-1"], "no page: undocumented");
same([summarizeRelease(r1, [row("FR-1", "R1")], items, [], new Set(["FR-1"])).undocumented, done.ready], [[], true], "a missing page does not block");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
