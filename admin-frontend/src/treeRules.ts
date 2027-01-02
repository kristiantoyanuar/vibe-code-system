// The page tree of the documents and the user guide (docs/documents-reader-plan.md): which branches are open. Pure functions, checked by
// admin-frontend/checks/tree.check.ts.

export type Branch = { code: string; parent: string | null };

/** The pages above one, outermost first. Stops at a page it has seen, should the parents ever form a circle. */
export function above<T extends Branch>(pages: ReadonlyMap<string, T>, code: string): T[] {
  const found: T[] = [];
  const seen = new Set([code]);
  for (let p = pages.get(code)?.parent; p && !seen.has(p) && pages.has(p); p = pages.get(p)!.parent) {
    seen.add(p);
    found.unshift(pages.get(p)!);
  }
  return found;
}

/** The open branches as they were kept in the browser; nothing when that is not a list of codes. */
export function kept(text: string | null): string[] {
  try {
    const value: unknown = JSON.parse(text ?? "[]");
    return Array.isArray(value) ? value.filter((code): code is string => typeof code === "string") : [];
  } catch {
    return [];
  }
}

/** A line of the tree: a page, or a group of pages when it has no address. */
export type TreeNode = { key: string; title: string; href?: string; note?: string; children: TreeNode[] };

/** The lines that have lines under them. */
export const branchesOf = (nodes: TreeNode[]): string[] =>
  nodes.flatMap((n) => (n.children.length ? [n.key, ...branchesOf(n.children)] : []));

/** The keys of the lines above one, outermost first; none when it is not in the tree. */
export function wayTo(nodes: TreeNode[], key: string): string[] {
  const search = (items: TreeNode[]): string[] | null => {
    for (const n of items) {
      if (n.key === key) return [];
      const below = search(n.children);
      if (below) return [n.key, ...below];
    }
    return null;
  };
  return search(nodes) ?? [];
}
