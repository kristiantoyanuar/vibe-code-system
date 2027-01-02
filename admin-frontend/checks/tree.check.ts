// Checks the document tree's open branches (src/treeRules.ts). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/tree.check.ts
import { above, kept } from "../src/treeRules.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const pages = new Map([["a", null], ["b", "a"], ["c", "b"], ["x", "y"], ["y", "x"], ["lost", "gone"]]
  .map(([code, parent]) => [code!, { code: code!, parent }]));
const codes = (code: string) => above(pages, code).map((p) => p.code);

same(codes("c"), ["a", "b"], "outermost first");
same(codes("a"), [], "a root");
same(codes("unknown"), [], "an unknown page");
same(codes("lost"), [], "a parent that is not there");
same(codes("x"), ["y"], "a circle ends");
same(kept('["a","b"]'), ["a", "b"], "kept codes");
same(kept(null), [], "nothing kept yet");
same(kept("{"), [], "not JSON");
same(kept('{"a":1}'), [], "not a list");
same(kept('["a",2]'), ["a"], "only codes");

console.log(`${checked} checks, ${failed} failed`);
if (failed) process.exit(1);
