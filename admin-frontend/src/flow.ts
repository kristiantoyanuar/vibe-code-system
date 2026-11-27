import type { Flow, FlowStep } from "./api";

/** Places a process on a page, top to bottom. Joins are not drawn: their lines go on to the next step. */
export type Box = { step: FlowStep; x: number; y: number; width: number; height: number; lines: string[] };
export type Arrow = { key: string; from: string; points: [number, number][]; label: string };
export type Drawing = { boxes: Box[]; arrows: Arrow[]; width: number; height: number };

const BETWEEN = 52;
const GAP = 36;
const HEIGHT = 44;
const LINE = 17;
const CHARS = 42;
const MARGIN = 20;

/** The question a fork asks, which is the condition on one of its two lines. */
export const question = (flow: Flow, fork: string) =>
  flow.lines.find((line) => line.from === fork && !line.otherwise)?.condition ?? "";

export const boxText = (flow: Flow, step: FlowStep) =>
  step.kind === "fork" ? `${question(flow, step.id)}?` : step.kind === "action" ? step.action! : step.id;

/** Breaks text at spaces, and inside a word only if it is longer than a line. Nothing is left out. */
function wrap(text: string): string[] {
  const lines: string[] = [];
  for (const word of text.split(" ").flatMap((w) => w.match(new RegExp(`.{1,${CHARS}}`, "g")) ?? [""])) {
    const last = lines[lines.length - 1];
    if (last !== undefined && last.length + word.length < CHARS) lines[lines.length - 1] = `${last} ${word}`;
    else lines.push(word);
  }
  return lines;
}

export function draw(flow: Flow): Drawing {
  const steps = new Map(flow.steps.map((step) => [step.id, step]));
  const out = (id: string) => flow.lines.filter((line) => line.from === id);
  const pastJoins = (id: string): string => (steps.get(id)!.kind === "join" ? pastJoins(out(id)[0].to) : id);

  const shown = flow.steps.filter((step) => step.kind !== "join");
  const edges = shown.flatMap((step) =>
    // The "yes" line first, so that it tends to be placed on the left.
    out(step.id)
      .sort((a, b) => Number(a.otherwise) - Number(b.otherwise))
      .map((line) => ({
        key: line.id,
        from: step.id,
        to: pastJoins(line.to),
        label: step.kind === "fork" ? (line.otherwise ? "no" : "yes") : "",
      })),
  );

  // A line back to a step already passed (a loop) is left out of the layering.
  const back = new Set<string>();
  const order: string[] = [];
  const seen = new Map<string, "open" | "done">();
  const visit = (id: string) => {
    seen.set(id, "open");
    order.push(id);
    for (const edge of edges.filter((e) => e.from === id)) {
      if (seen.get(edge.to) === "open") back.add(edge.key);
      else if (!seen.has(edge.to)) visit(edge.to);
    }
    seen.set(id, "done");
  };
  visit(shown.find((step) => step.kind === "start")!.id);
  const forward = edges.filter((edge) => !back.has(edge.key));

  // Each step goes one row below the lowest step leading to it.
  const row = new Map(order.map((id) => [id, 0]));
  for (let pass = 0; pass < order.length; pass++) {
    forward.forEach((e) => row.set(e.to, Math.max(row.get(e.to)!, row.get(e.from)! + 1)));
  }

  // A line crossing several rows gets an empty place in each, so it does not run through boxes.
  type Slot = { id: string; width: number; x: number; above: Slot[]; below: Slot[] };
  const rows: Slot[][] = [];
  const slot = (id: string, at: number, width: number) => {
    const made: Slot = { id, width, x: 0, above: [], below: [] };
    (rows[at] ??= []).push(made);
    return made;
  };
  const linesOf = (id: string) => {
    const step = steps.get(id)!;
    return step.kind === "start" || step.kind === "end" ? [step.kind] : wrap(boxText(flow, step));
  };
  const widthOf = (id: string) =>
    ["start", "end"].includes(steps.get(id)!.kind) ? 96 : Math.max(150, ...linesOf(id).map((l) => l.length * 7.4 + 36));
  // A person or action box has a second, smaller line saying who does it.
  const heightOf = (id: string) => {
    const doer = ["wait", "action"].includes(steps.get(id)!.kind) ? 1 : 0;
    return Math.max(HEIGHT, (linesOf(id).length + doer) * LINE + 12);
  };
  const slots = new Map(order.map((id) => [id, slot(id, row.get(id)!, widthOf(id))]));
  const paths = forward.map((edge) => {
    const path = [slots.get(edge.from)!];
    for (let at = row.get(edge.from)! + 1; at < row.get(edge.to)!; at++) path.push(slot(`${edge.key}@${at}`, at, 8));
    path.push(slots.get(edge.to)!);
    path.slice(1).forEach((to, i) => {
      to.above.push(path[i]);
      path[i].below.push(to);
    });
    return { edge, path };
  });

  // Order each row by where its neighbours are, then pull boxes under them without overlapping.
  const place = (list: Slot[], wanted: (s: Slot) => number) => {
    list.forEach((s, i) => {
      const least = i ? list[i - 1].x + (list[i - 1].width + s.width) / 2 + GAP : -Infinity;
      s.x = Math.max(least, wanted(s));
    });
    const shift = list.reduce((sum, s) => sum + wanted(s) - s.x, 0) / list.length;
    list.forEach((s) => (s.x += shift));
  };
  rows.forEach((list) => place(list, () => 0));
  const mean = (list: Slot[], otherwise: number) => (list.length ? list.reduce((sum, s) => sum + s.x, 0) / list.length : otherwise);
  for (let pass = 0; pass < 8; pass++) {
    const down = pass % 2 === 0;
    for (const list of down ? rows : [...rows].reverse()) {
      const near = (s: Slot) => mean(down ? s.above : s.below, s.x);
      if (pass < 4) list.sort((a, b) => near(a) - near(b));
      place(list, near);
    }
  }

  const left = Math.min(...rows.flat().map((s) => s.x - s.width / 2));
  rows.flat().forEach((s) => (s.x += MARGIN - left));
  const right = Math.max(...rows.flat().map((s) => s.x + s.width / 2));
  const rowHeight = rows.map((_, at) => Math.max(HEIGHT, ...order.filter((id) => row.get(id) === at).map(heightOf)));
  const top = (at: number) => MARGIN + rowHeight.slice(0, at).reduce((sum, h) => sum + h + BETWEEN, 0);
  const bottom = (id: string) => top(row.get(id)!) + heightOf(id);

  const boxes = order.map((id) => {
    const s = slots.get(id)!;
    return { step: steps.get(id)!, x: s.x, y: top(row.get(id)!), width: s.width, height: heightOf(id), lines: linesOf(id) };
  });
  const arrows: Arrow[] = paths.map(({ edge, path }) => {
    const first = row.get(edge.from)!;
    const points: [number, number][] = [[path[0].x, bottom(edge.from)]];
    path.slice(1, -1).forEach((s, i) => points.push([s.x, top(first + i + 1)], [s.x, top(first + i + 1) + rowHeight[first + i + 1]]));
    points.push([path[path.length - 1].x, top(row.get(edge.to)!)]);
    return { key: edge.key, from: edge.from, points, label: edge.label };
  });
  // Loops go round the right-hand side.
  edges.filter((edge) => back.has(edge.key)).forEach((edge, i) => {
    const from = slots.get(edge.from)!;
    const to = slots.get(edge.to)!;
    const side = right + 24 + i * 14;
    const fromY = top(row.get(edge.from)!) + heightOf(edge.from) / 2;
    const toY = top(row.get(edge.to)!) + heightOf(edge.to) / 2;
    arrows.push({
      key: edge.key,
      from: edge.from,
      label: edge.label,
      points: [[from.x + from.width / 2, fromY], [side, fromY], [side, toY], [to.x + to.width / 2, toY]],
    });
  });

  return {
    boxes,
    arrows,
    width: right + MARGIN + (back.size ? 24 + back.size * 14 : 0),
    height: top(rows.length - 1) + rowHeight[rows.length - 1] + MARGIN,
  };
}
