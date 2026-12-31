// Checks the generated specification (src/specificationRules.ts). A plain program, like coverage.check.ts:
//   node admin-frontend/checks/specification.check.ts
import { buildSpecification, numbered, type SpecItem } from "../src/specificationRules.ts";

let checked = 0;
let failed = 0;
const same = (actual: unknown, expected: unknown, what: string) => {
  checked++;
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    failed++;
    console.log(`FAILED ${what}: got ${JSON.stringify(actual)}, wanted ${JSON.stringify(expected)}`);
  }
};

const item = (code: string, type: string, module: string | null, release: string | null = null, status = "agreed"): SpecItem =>
  ({ code, type, title: code, description: code === "FR-2" ? "" : "text", status, version: 1, module, release, priority: null });
const link = (from: string, relation: string, to: string, status = "agreed") =>
  ({ from, relation, to, condition: "", status, version: 1, needs_review: false, review_reason: "" });
const modules = [
  { code: "FIN", name: "Finance", parent: null, requirements: 0 },
  { code: "GL", name: "Ledger", parent: "FIN", requirements: 0 },
  { code: "AP", name: "Payables", parent: null, requirements: 0 },
];
const data = {
  items: [
    item("BR-1", "business_requirement", "GL"), item("FR-1", "functional_requirement", "GL", "R1"),
    item("FR-2", "functional_requirement", "GL", "R2"), item("FR-3", "functional_requirement", "FIN", "R1", "draft"),
    item("NFR-1", "non_functional", null, "R1"), item("AC-1", "acceptance_criterion", "GL"),
    item("RULE-1", "business_rule", "GL"), item("ROLE-A", "role", null),
  ],
  links: [link("FR-1", "refines", "BR-1"), link("FR-2", "refines", "BR-1"), link("AC-1", "verifies", "FR-1"), link("RULE-1", "constrains", "FR-1"), link("ROLE-A", "can", "FR-1")],
};
const outline = (filter: Parameters<typeof buildSpecification>[2]) =>
  buildSpecification(data, modules, filter).flatMap((s) => [`${s.number} ${s.code}`, ...numbered(s).map((e) => `${e.number} ${e.entry.item.code}`)]);

same(outline({}), ["1 FIN", "1.1 GL", "1.1.1 BR-1", "1.1.1.1 FR-1", "1.1.1.2 FR-2", "2 SHARED", "2.1 NFR-1"], "module order, functions under their business requirement");
same(outline({ drafts: true }).slice(0, 3), ["1 FIN", "1.2 FR-3", "1.1 GL"], "a parent's own requirements are numbered after its sub-modules");
same(outline({ release: "R1" }), ["1 FIN", "1.1 GL", "1.1.1 BR-1", "1.1.1.1 FR-1", "2 SHARED", "2.1 NFR-1"], "a release keeps the business requirement above its functions");
same(outline({ module: "GL" }), ["1 FIN", "1.1 GL", "1.1.1 BR-1", "1.1.1.1 FR-1", "1.1.1.2 FR-2"], "a sub-module keeps its parent as a heading");

const fr1 = buildSpecification(data, modules, {})[1].entries[0].children[0];
same([fr1.criteria.map((c) => c.code), fr1.rules.map((c) => c.code), fr1.who.map((w) => [w.role.code, w.relation]), fr1.gaps],
  [["AC-1"], ["RULE-1"], [["ROLE-A", "can"]], []], "what belongs to a function");
same(buildSpecification(data, modules, {})[1].entries[0].children[1].gaps, ["No description recorded.", "No acceptance criteria."], "gaps are said");

console.log(`${checked} checks, ${failed} failed`);
process.exit(failed ? 1 : 0);
