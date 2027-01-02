// Checks what counts as documented (src/guideRules.ts). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/guide.check.ts
import { documented, guideTree, modulePath, outOfDate, pagesOf, snapshot, translationGap, type Guide, type GuidePage } from "../src/guideRules.ts";
import { branchesOf, wayTo, type TreeNode } from "../src/treeRules.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const page = (code: string, requirements: string[], status: "current" | "out of date"): GuidePage => ({
  translations: {},
  code, version: 1, title: code, module: null, position: 1, updated_at: "", status, changed: status === "current" ? [] : requirements,
  requirements: Object.fromEntries(requirements.map((r) => [r, 1])),
});
const guide: Guide = { languages: [], pages: [page("a", ["FR-1"], "current"), page("b", ["FR-2", "FR-1"], "out of date")], missing: [] };

same([...documented(guide)], ["FR-1"], "only a current page documents");
same(pagesOf(guide, "FR-1").map((p) => p.code), ["a", "b"], "the pages that name a requirement");
same(outOfDate(guide).map((p) => p.code), ["b"], "out of date");

const modules = [
  { code: "M2", name: "Payables", parent: null },
  { code: "M1", name: "Finance", parent: null },
  { code: "M1a", name: "Ledger", parent: "M1" },
  { code: "M3", name: "Empty", parent: null },
];
const at = (code: string, module: string | null) => ({ ...page(code, ["FR-1"], "current"), module });
const tree = guideTree([at("post", "M1a"), at("start", null), at("pay", "M2"), at("money", "M1"), at("lost", "M9")], modules, (code) => `#guide/${code}`);
const shape = (nodes: TreeNode[]): unknown[] => nodes.map((n) => (n.children.length ? [n.title, shape(n.children)] : n.key));
same(shape(tree), ["start", "lost", ["Finance", ["money", ["Ledger", ["post"]]]], ["Payables", ["pay"]]], "pages by module");
same(wayTo(tree, "post"), ["module:M1", "module:M1a"], "the branches above a page");
same(wayTo(tree, "gone"), [], "a page that is not there");
same(branchesOf(tree), ["module:M1", "module:M1a", "module:M2"], "the branches");
same(modulePath(modules, "M1a"), ["Finance", "Ledger"], "module names, outermost first");
same(modulePath(modules, null), [], "no module");

same(
  snapshot({ version: 1, title: "Post", module: null, requirements: { "FR-2": 1, "FR-1": 3 }, body: "Press.", reason: "", created_at: "", source_version: null }),
  "Post\nModule: None\nExplains: FR-1 v3, FR-2 v1\n\nPress.",
  "a version as lines",
);

const translated: GuidePage = { ...at("post", null), translations: { id: { version: 1, title: "Posting", status: "behind" } } };
same([translationGap(translated, "id"), translationGap(at("x", null), "id"), translationGap(translated, undefined)],
  ["translation behind", "not translated", undefined], "what a translation lacks");
same(guideTree([translated, at("pay", null)], [], (code) => code, "id").map((n) => [n.title, n.note]),
  [["Posting", "translation behind"], ["pay", "not translated"]], "the tree in a translation");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
