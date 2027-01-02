export type Line = { kind: "same" | "add" | "del" | "gap"; text: string };

const lines = (text: string | null) => (text === null ? [] : text.replace(/\r\n/g, "\n").replace(/\n$/, "").split("\n"));

/** Above this, the changed parts are shown as one block removed and one added, to keep the page responsive. */
const MAX_CELLS = 4_000_000;
const CONTEXT = 3;

/** Every item of both, in order, marked as kept, removed or added. Items are the same when `key` says so. */
export function compare(a: string[], b: string[], key: (item: string) => string = (item) => item): Line[] {
  let start = 0;
  while (start < a.length && start < b.length && key(a[start]) === key(b[start])) start++;
  let end = 0;
  while (end < a.length - start && end < b.length - start && key(a[a.length - 1 - end]) === key(b[b.length - 1 - end])) end++;

  const all: Line[] = b.slice(0, start).map((text) => ({ kind: "same", text }));
  const x = a.slice(start, a.length - end);
  const y = b.slice(start, b.length - end);
  if (x.length * y.length > MAX_CELLS) {
    all.push(...x.map((text): Line => ({ kind: "del", text })), ...y.map((text): Line => ({ kind: "add", text })));
  } else {
    // Longest common subsequence, filled from the end so that it can be walked from the start.
    const width = y.length + 1;
    const common = new Int32Array((x.length + 1) * width);
    for (let i = x.length - 1; i >= 0; i--)
      for (let j = y.length - 1; j >= 0; j--)
        common[i * width + j] = key(x[i]) === key(y[j])
          ? common[(i + 1) * width + j + 1] + 1
          : Math.max(common[(i + 1) * width + j], common[i * width + j + 1]);
    let i = 0;
    let j = 0;
    while (i < x.length || j < y.length) {
      if (i < x.length && j < y.length && key(x[i]) === key(y[j])) {
        all.push({ kind: "same", text: y[j++] });
        i++;
      } else if (i < x.length && (j === y.length || common[(i + 1) * width + j] >= common[i * width + j + 1])) {
        all.push({ kind: "del", text: x[i++] });
      } else {
        all.push({ kind: "add", text: y[j++] });
      }
    }
  }

  all.push(...b.slice(b.length - end).map((text): Line => ({ kind: "same", text })));
  return all;
}

/** What changed between two texts, line by line, with a few unchanged lines around each change. */
export function diff(before: string | null, after: string | null): Line[] {
  const a = lines(before);
  const b = lines(after);
  const all = compare(a, b);

  const near = all.map(() => false);
  all.forEach((line, n) => {
    if (line.kind !== "same") for (let k = Math.max(0, n - CONTEXT); k <= Math.min(all.length - 1, n + CONTEXT); k++) near[k] = true;
  });
  const shown: Line[] = [];
  all.forEach((line, n) => {
    if (near[n]) shown.push(line);
    else if (shown[shown.length - 1]?.kind !== "gap") shown.push({ kind: "gap", text: "..." });
  });
  return shown;
}
