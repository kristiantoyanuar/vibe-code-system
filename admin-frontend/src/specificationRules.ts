// The generated specification (docs/admin-information-architecture.md, section 4): the requirements in the order of a
// document, with what belongs to each. Pure functions over GET /admin-api/documentation/specification, so they can be
// checked without a server (admin-frontend/checks/specification.check.ts).

import type { Link, RequirementExperience } from "./api";
import type { Module } from "./modules";

export type SpecItem = {
  code: string;
  type: string;
  title: string;
  description: string | null;
  status: string;
  version: number;
  module: string | null;
  release: string | null;
  priority: string | null;
  experience?: RequirementExperience;
  experienceStatus?: string;
};
export type SpecData = { items: SpecItem[]; links: Link[] };

export type Entry = {
  item: SpecItem;
  rules: SpecItem[];
  criteria: SpecItem[];
  /** Roles and what they may or may not do with it. */
  who: { role: SpecItem; relation: string; condition: string }[];
  needs: string[];
  /** What the specification lacks here, said in the document. */
  gaps: string[];
  /** Functional requirements under a business requirement. */
  children: Entry[];
};

/** `subsections` is how many sub-modules are numbered directly under it; its own requirements are numbered after them. */
export type Section = { number: string; code: string; title: string; depth: number; subsections: number; entries: Entry[] };

export type Filter = { module?: string; release?: string; drafts?: boolean };

const byCode = (a: { code: string }, b: { code: string }) => a.code.localeCompare(b.code, undefined, { numeric: true });
const MAIN = ["business_requirement", "functional_requirement", "non_functional"];

export function buildSpecification(data: SpecData, modules: Module[], filter: Filter): Section[] {
  const shown = new Map(data.items.filter((i) => filter.drafts || i.status === "agreed").map((i) => [i.code, i]));
  const links = data.links.filter((l) => (filter.drafts || l.status === "agreed") && shown.has(l.from) && shown.has(l.to));
  const from = (relation: string, to: string) =>
    links.filter((l) => l.relation === relation && l.to === to).map((l) => shown.get(l.from)!).sort(byCode);

  const entry = (item: SpecItem, children: Entry[] = []): Entry => {
    const criteria = from("verifies", item.code);
    const gaps: string[] = [];
    if (!item.description?.trim()) gaps.push("No description recorded.");
    if (item.type === "functional_requirement" && !criteria.length) gaps.push("No acceptance criteria.");
    return {
      item,
      rules: from("constrains", item.code),
      criteria,
      who: links
        .filter((l) => (l.relation === "can" || l.relation === "cannot") && l.to === item.code)
        .map((l) => ({ role: shown.get(l.from)!, relation: l.relation, condition: l.condition })),
      needs: links.filter((l) => l.relation === "depends_on" && l.from === item.code).map((l) => l.to).sort(),
      gaps,
      children,
    };
  };

  const release = (i: SpecItem) => !filter.release || (filter.release === "none" ? !i.release : i.release === filter.release);
  const main = [...shown.values()].filter((i) => MAIN.includes(i.type)).sort(byCode);
  // A function is listed under the business requirement it refines when both are in the same module; otherwise on its own.
  const parentOf = new Map<string, string>();
  for (const l of links.filter((l) => l.relation === "refines")) {
    const [child, parent] = [shown.get(l.from)!, shown.get(l.to)!];
    if (child.module === parent.module && !parentOf.has(child.code)) parentOf.set(child.code, parent.code);
  }

  const entriesOf = (module: string | null): Entry[] =>
    main
      .filter((i) => i.module === module && !parentOf.has(i.code))
      .flatMap((item) => {
        const children = main.filter((c) => parentOf.get(c.code) === item.code && release(c)).map((c) => entry(c));
        // A business requirement is kept for its own release or for a function of the release under it.
        return release(item) || children.length ? [entry(item, children)] : [];
      });

  // With a module chosen, a parent of it is only its heading.
  const inScope = (module: Module): boolean =>
    !filter.module || module.code === filter.module || module.parent === filter.module;
  const walk = (module: Module, number: string, depth: number): Section[] => {
    const entries = inScope(module) ? entriesOf(module.code) : [];
    const below: Section[] = [];
    let subsections = 0;
    for (const sub of modules.filter((m) => m.parent === module.code)) {
      const found = walk(sub, `${number}.${subsections + 1}`, depth + 1);
      if (found.length) {
        below.push(...found);
        subsections++;
      }
    }
    if (!entries.length && !below.length) return [];
    return [{ number, code: module.code, title: module.name, depth, subsections, entries }, ...below];
  };

  const sections: Section[] = [];
  let top = 0;
  for (const module of modules.filter((m) => !m.parent)) {
    const found = walk(module, String(top + 1), 0);
    if (found.length) {
      sections.push(...found);
      top++;
    }
  }
  if (!filter.module || filter.module === "SHARED") {
    const entries = entriesOf(null);
    if (entries.length) {
      sections.push({ number: String(top + 1), code: "SHARED", title: "General (no module)", depth: 0, subsections: 0, entries });
    }
  }
  return sections;
}

/** Numbers each requirement under its section: 1.1.3, and 1.1.3.1 for a function under a business requirement. */
export function numbered(section: Section): { number: string; depth: number; entry: Entry }[] {
  return section.entries.flatMap((entry, i) => {
    const number = `${section.number}.${section.subsections + i + 1}`;
    return [
      { number, depth: 0, entry },
      ...entry.children.map((child, n) => ({ number: `${number}.${n + 1}`, depth: 1, entry: child })),
    ];
  });
}
