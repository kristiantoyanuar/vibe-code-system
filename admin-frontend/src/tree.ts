import type { Item, Link, Release } from "./api";
import type { Module } from "./modules";

/** Levels: 0 module, 1 business requirement or folder, 2 function, 3 rules, tests and questions. */
export type Node = { id: string; level: number; code?: string; name?: string; children: Node[]; context?: boolean };

export type Arrange = "br" | "priority" | "release" | "status";

export const PRIORITIES = ["must", "should", "could", "wont"];
export const PLANNED = ["business_requirement", "functional_requirement", "non_functional"];

export const byCode = (a: string, b: string) => a.localeCompare(b, undefined, { numeric: true });

/** Links that are not dropped, looked up from either end. */
export function indexLinks(links: Link[]) {
  const into = new Map<string, Link[]>();
  const outOf = new Map<string, Link[]>();
  for (const link of links.filter((l) => l.status !== "dropped")) {
    into.set(link.to, [...(into.get(link.to) ?? []), link]);
    outOf.set(link.from, [...(outOf.get(link.from) ?? []), link]);
  }
  return {
    sources: (code: string, relation: string) => (into.get(code) ?? []).filter((l) => l.relation === relation).map((l) => l.from),
    targets: (code: string, relation: string) => (outOf.get(code) ?? []).filter((l) => l.relation === relation).map((l) => l.to),
  };
}

export type Index = ReturnType<typeof indexLinks>;

/** The same warnings the server gives for one item, for marking rows. */
export function planWarnings(item: Item, items: Map<string, Item>, index: Index, releases: Release[]) {
  const releaseOrder = (code: string) => releases.findIndex((r) => r.code === code);
  return index.targets(item.code, "depends_on").flatMap((code) => {
    const need = items.get(code);
    const found: string[] = [];
    if (!need) return found;
    if (item.priority && need.priority && PRIORITIES.indexOf(need.priority) > PRIORITIES.indexOf(item.priority)) {
      found.push(`${code} has a lower priority (${need.priority})`);
    }
    if (item.release && (!need.release || releaseOrder(need.release) > releaseOrder(item.release))) {
      found.push(need.release ? `${code} is in a later release (${need.release})` : `${code} has no release`);
    }
    return found;
  });
}

/**
 * Module, sub-module, business requirement, function, then its rules, tests and questions. Anything the tree
 * cannot place goes in a folder, so nothing given in `items` is hidden.
 */
export function buildTree(
  items: Map<string, Item>,
  index: Index,
  modules: Module[],
  releases: Release[],
  arrange: Arrange,
  compare: (a: Item, b: Item) => number,
): Node[] {
  const used = new Set<string>();
  const all = [...items.values()];

  const sort = (nodes: Node[]) =>
    nodes.sort((a, b) => (a.code && b.code ? compare(items.get(a.code)!, items.get(b.code)!) : a.code ? -1 : b.code ? 1 : 0));
  const known = (codes: string[]) => codes.filter((code) => items.has(code));

  const leaf = (path: string, code: string, level: number): Node => {
    used.add(code);
    return { id: `${path}/${code}`, code, level, children: [] };
  };
  const parent = (path: string, code: string, level: number, children: (id: string) => Node[]): Node => {
    const node = leaf(path, code, level);
    node.children = sort(children(node.id));
    return node;
  };
  const details = (path: string, codes: string[]) => known(codes).map((code) => leaf(path, code, 3));
  const functionNode = (path: string, code: string) =>
    parent(path, code, 2, (id) =>
      details(id, [...index.sources(code, "constrains"), ...index.sources(code, "verifies"), ...index.sources(code, "blocks")]),
    );
  const folder = (path: string, name: string, children: (id: string) => Node[]): Node => {
    const id = `${path}/${name}`;
    return { id, name, level: 1, children: sort(children(id)) };
  };

  const content = (path: string, module: string): Node[] => {
    const own = all.filter((item) => item.module === module && item.type !== "role");
    if (arrange === "br") {
      return sort(
        own.filter((item) => item.type === "business_requirement").map((item) =>
          parent(path, item.code, 1, (id) => [
            ...known(index.sources(item.code, "refines")).map((code) => functionNode(id, code)),
            ...details(id, index.sources(item.code, "blocks")),
          ]),
        ),
      );
    }
    const planned = own.filter((item) => PLANNED.includes(item.type));
    const group = (item: Item) => (arrange === "status" ? item.status : item[arrange]) ?? "";
    const rank = (value: string) =>
      !value ? 999 : arrange === "priority" ? PRIORITIES.indexOf(value) : arrange === "release" ? releases.findIndex((r) => r.code === value) : 0;
    const name = (value: string) => {
      if (!value) return "Not set";
      const release = arrange === "release" && releases.find((r) => r.code === value);
      return release ? `${release.code} ${release.name}` : value;
    };
    return [...new Set(planned.map(group))]
      .sort((a, b) => rank(a) - rank(b) || byCode(a, b))
      .map((value) =>
        folder(path, name(value), (id) =>
          planned
            .filter((item) => group(item) === value)
            .map((item) =>
              item.type === "functional_requirement"
                ? functionNode(id, item.code)
                : parent(id, item.code, item.type === "business_requirement" ? 1 : 2, (own) =>
                    details(own, index.sources(item.code, "blocks")),
                  ),
            ),
        ),
      );
  };

  const moduleNode = (module: Module): Node => {
    const id = `m:${module.code}`;
    const subModules = modules.filter((m) => m.parent === module.code).map(moduleNode);
    return { id, code: undefined, name: module.name, level: 0, children: [...subModules, ...content(id, module.code)] };
  };
  const roots = modules.filter((m) => !m.parent).map(moduleNode);

  // Only after every module is built is it known what the tree did not reach.
  const addRest = (module: Module, node: Node) => {
    modules.filter((m) => m.parent === module.code).forEach((sub, i) => addRest(sub, node.children[i]));
    const rest = all.filter((item) => item.module === module.code && item.type !== "role" && !used.has(item.code));
    const groups: [string, Item[]][] = [
      ["Non-functional", rest.filter((item) => item.type === "non_functional")],
      ["Not attached", rest.filter((item) => item.type !== "non_functional")],
    ];
    for (const [name, list] of groups) {
      if (list.length) node.children.push(folder(node.id, name, (id) => list.map((item) => leaf(id, item.code, 2))));
    }
  };
  modules.filter((m) => !m.parent).forEach((module, i) => addRest(module, roots[i]));

  const loose = all.filter((item) => !item.module && item.type !== "role" && !used.has(item.code));
  const roles = all.filter((item) => item.type === "role");
  for (const [name, list] of [["No module", loose], ["Roles", roles]] as const) {
    if (list.length) roots.push({ id: name, name, level: 0, children: sort(list.map((item) => leaf(name, item.code, 2))) });
  }
  return roots;
}

/** Keeps what matches, with the parents above it. Empty folders and modules go. */
export function prune(nodes: Node[], matches: Set<string>): Node[] {
  return nodes.flatMap((node) => {
    const children = prune(node.children, matches);
    const self = !!node.code && matches.has(node.code);
    return self || children.length ? [{ ...node, children, context: !!node.code && !self }] : [];
  });
}

/** How many different business and functional requirements are under a node. */
export function countUnder(node: Node, items: Map<string, Item>) {
  const found = new Set<string>();
  const walk = (n: Node) => {
    const type = n.code && items.get(n.code)?.type;
    if (type === "business_requirement" || type === "functional_requirement") found.add(n.code!);
    n.children.forEach(walk);
  };
  node.children.forEach(walk);
  return found.size || node.children.length;
}

/** The ids above the first place an item appears. */
export function pathTo(nodes: Node[], code: string): Node[] | null {
  for (const node of nodes) {
    if (node.code === code) return [];
    const below = pathTo(node.children, code);
    if (below) return [node, ...below];
  }
  return null;
}
