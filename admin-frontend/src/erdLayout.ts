import type { Relation, Table } from "./api";

/**
 * Where to draw each table and line. Tables that are pointed at stand to the left of those pointing at them.
 * Lines run in the gaps between columns; one that has to pass a whole column goes underneath everything, so
 * no line crosses a table.
 */

export const ROW = 20;
export const HEAD = 28;
const CHAR = 7;
const LANE = 10;

export type Placed = { table: Table; layer: number; x: number; y: number; width: number; height: number };
export type Line = { relation: Relation; points: [number, number][] };

/** The short form of a column's definition, for the box. The full text is in the list below the diagram. */
export const type = (definition: string) =>
  definition
    .split(/ not null| default | identity/)[0]
    .replace("character varying", "varchar")
    .replace("timestamp with time zone", "timestamptz");

function layers(tables: Table[], relations: Relation[]): Map<string, number> {
  const parents = (name: string) => relations.filter((r) => r.from === name && r.to !== name).map((r) => r.to);
  const layer = new Map<string, number>();
  const visit = (name: string, seen: Set<string>): number => {
    const known = layer.get(name);
    if (known !== undefined) return known;
    seen.add(name);
    // A table already on the way here closes a circle: leave that key out of the placing.
    const value = Math.max(0, ...parents(name).filter((p) => !seen.has(p)).map((p) => visit(p, seen) + 1));
    seen.delete(name);
    layer.set(name, value);
    return value;
  };
  tables.forEach((t) => visit(t.name, new Set()));
  // Move a table that points at nothing next to the first table that points at it.
  tables.forEach((t) => {
    if (parents(t.name).length) return;
    const children = relations.filter((r) => r.to === t.name && r.from !== t.name).map((r) => layer.get(r.from)!);
    if (children.length) layer.set(t.name, Math.max(0, Math.min(...children) - 1));
  });
  return layer;
}

export function draw(tables: Table[], relations: Relation[]) {
  const layer = layers(tables, relations);
  const columns: Table[][] = [];
  [...tables]
    .sort((a, b) => a.name.localeCompare(b.name))
    .forEach((t) => (columns[layer.get(t.name)!] ??= []).push(t));
  const filled = columns.filter(Boolean);
  const column = new Map(filled.flatMap((list, i) => list.map((t) => [t.name, i] as const)));

  // Order each column by where its parents are, to keep lines short.
  const order = new Map<string, number>();
  filled.forEach((list) => {
    const wish = (t: Table) => {
      const at = relations.filter((r) => r.from === t.name && order.has(r.to)).map((r) => order.get(r.to)!);
      return at.length ? at.reduce((a, b) => a + b, 0) / at.length : Number.MAX_SAFE_INTEGER;
    };
    list.sort((a, b) => wish(a) - wish(b) || a.name.localeCompare(b.name));
    list.forEach((t, i) => order.set(t.name, i));
  });

  const width = (t: Table) =>
    Math.max(
      170,
      t.name.length * 8 + 90,
      ...t.columns.map((c) => (c.name.length + type(c.definition).length) * CHAR + 70),
    );

  // How many vertical line pieces each gap holds. Gap i is left of column i; the last is right of everything.
  const used = new Array<number>(filled.length + 1).fill(0);
  type Plan = { relation: Relation; out: [number, number]; in?: [number, number]; below: boolean };
  const plans: Plan[] = relations.map((relation) => {
    const from = column.get(relation.from)!;
    const to = column.get(relation.to)!;
    const slot = (gap: number): [number, number] => [gap, used[gap]++];
    // To the next column on the left: one vertical piece in the gap between.
    if (from - to === 1) return { relation, out: slot(from), below: false };
    // Itself or the same column: loop out to the right.
    if (from === to) return { relation, out: slot(from + 1), below: false };
    // Otherwise down, along underneath, and up again next to the target.
    return { relation, out: slot(from), in: slot(to + 1), below: true };
  });

  const gaps = used.map((n, i) => (i === 0 && !n ? 0 : Math.max(i === filled.length && !n ? 0 : 60, (n + 3) * LANE)));
  const placed = new Map<string, Placed>();
  const lefts: number[] = [];
  let x = 10;
  let bottom = 0;
  filled.forEach((list, i) => {
    x += gaps[i];
    lefts[i] = x;
    const wide = Math.max(...list.map(width));
    let y = 10;
    list.forEach((table) => {
      const height = HEAD + table.columns.length * ROW + 4;
      placed.set(table.name, { table, layer: i, x, y, width: wide, height });
      y += height + 28;
    });
    bottom = Math.max(bottom, y);
    x += wide;
  });
  const total = x + gaps[filled.length] + 10;
  const gapStart = (gap: number) =>
    gap === 0 ? 10 : lefts[gap - 1] + placed.get(filled[gap - 1][0].name)!.width;
  const at = ([gap, slot]: [number, number]) => gapStart(gap) + (slot + 2) * LANE;

  // The height of the first column of a key. Several keys to one target row end a little apart.
  const rowY = (name: string, columnName: string) => {
    const box = placed.get(name)!;
    const index = Math.max(0, box.table.columns.findIndex((c) => c.name === columnName));
    return box.y + HEAD + index * ROW + ROW / 2;
  };
  const arrived = new Map<string, number>();
  let lanes = 0;
  const lines: Line[] = plans.map(({ relation, out, in: back, below }) => {
    const from = placed.get(relation.from)!;
    const to = placed.get(relation.to)!;
    const y1 = rowY(relation.from, relation.fromColumns[0]);
    const key = `${relation.to}.${relation.toColumns[0]}`;
    const n = arrived.get(key) ?? 0;
    arrived.set(key, n + 1);
    const y2 = rowY(relation.to, relation.toColumns[0]) + ((n % 5) - Math.min(n % 5, 1) * 2) * 3;

    if (from.layer === to.layer) {
      const right = from.x + from.width;
      const x2 = to.x + to.width;
      // A key to the same row still needs a visible loop.
      const end = Math.abs(y2 - y1) < 8 ? y1 - ROW / 2 - 4 : y2;
      return { relation, points: [[right, y1], [at(out), y1], [at(out), end], [x2, end]] };
    }
    const target = to.x + to.width;
    if (!below) return { relation, points: [[from.x, y1], [at(out), y1], [at(out), y2], [target, y2]] };
    const lane = bottom + lanes++ * LANE;
    return {
      relation,
      points: [[from.x, y1], [at(out), y1], [at(out), lane], [at(back!), lane], [at(back!), y2], [target, y2]],
    };
  });

  return { boxes: [...placed.values()], lines, width: total, height: bottom + lanes * LANE + 10 };
}
