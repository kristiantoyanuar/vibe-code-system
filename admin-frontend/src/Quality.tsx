import { Search, Select, SelectItem, Table, TableBody, TableCell, TableRow, Tag, Tile } from "@carbon/react";
import { useEffect, useState } from "react";
import { API, type Release, useApi } from "./api";
import { ModuleSelect, useModules } from "./modules";
import {
  buildCoverage, filterByStatus, filterCoverage, LABELS, ORDER, summarize,
  type Coverage, type Evidence, type Node, type Status,
} from "./coverage";
import { PRIORITIES } from "./tree";
import { Message, when } from "./ui";

const FILTERS = ["module", "release", "priority", "status", "text"];
const MARKS: Record<Status, string> = { passed: "✓", failed: "✗", stale: "▒", notrun: "·", uncovered: "░", nocriteria: "○" };
const TAGS: Record<Status, "green" | "red" | "warm-gray" | "gray" | "cool-gray" | "purple"> = {
  passed: "green", failed: "red", stale: "warm-gray", notrun: "gray", uncovered: "cool-gray", nocriteria: "purple",
};

type Props = { selected?: string; params: URLSearchParams; refresh: number };

function Mark({ status }: { status: Status }) {
  return <span className={`mark ${status}`} title={LABELS[status]} aria-label={LABELS[status]}>{MARKS[status]}</span>;
}

/** "3/5 passed" for a requirement or module: how many of its criteria pass. */
function Counts({ node }: { node: Node }) {
  const { counts } = node;
  const total = counts.passed + counts.failed + counts.stale + counts.notrun + counts.uncovered;
  if (!total && !node.withoutCriteria) return null;
  const tip = ORDER.filter((s) => s !== "nocriteria")
    .map((s) => `${counts[s as keyof typeof counts]} ${LABELS[s].toLowerCase()}`)
    .concat(node.withoutCriteria ? [`${node.withoutCriteria} without criteria`] : []).join(", ");
  return <span className="rollup" title={tip}>{total ? `${counts.passed}/${total} passed` : "no criteria"}</span>;
}

/** The share of criteria in each status, as one bar. */
function Spread({ counts, total }: { counts: Record<"passed" | "failed" | "stale" | "notrun" | "uncovered", number>; total: number }) {
  if (!total) return <p className="muted">No acceptance criteria yet.</p>;
  const parts = ["passed", "failed", "stale", "notrun", "uncovered"] as const;
  return (
    <div className="spread" role="img" aria-label={parts.map((p) => `${counts[p]} ${LABELS[p].toLowerCase()}`).join(", ")}>
      {parts.map((p) => counts[p] > 0 && <span key={p} className={p} style={{ flexGrow: counts[p] }} title={`${LABELS[p]}: ${counts[p]}`} />)}
    </div>
  );
}

function Tiles({ data }: { data: Coverage }) {
  const s = summarize(data);
  const tile = (label: string, value: string, note?: string, cls = "") => (
    <Tile className={`stat ${cls}`}><div className="label">{label}</div><div className="value">{value}</div><div className="note">{note ?? " "}</div></Tile>
  );
  const pct = (v: number | null) => (v === null ? "–" : `${v} %`);
  return (
    <>
      <div className="stats">
        {tile("Criteria covered", pct(s.coveredPct), `${s.covered} / ${s.criteria}`)}
        {tile("Pass rate", pct(s.passRate), `${s.passed} / ${s.covered} covered`)}
        {tile("Failed", String(s.failed), undefined, s.failed ? "failed" : "")}
        {tile("Stale", String(s.stale), "run on an older version", s.stale ? "stale" : "")}
        {tile("Requirements without criteria", `${s.withoutCriteria} / ${s.requirements}`)}
      </div>
      <Spread counts={s} total={s.criteria} />
    </>
  );
}

/** Where the tests of one node are, and what they said. */
function TestRow({ row }: { row: Evidence }) {
  const status = row.outcome === "passed" ? (row.on_live_version ? "passed" : "stale") : row.outcome === "skipped" ? "notrun" : row.on_live_version ? "failed" : "stale";
  return (
    <TableRow>
      <TableCell><Mark status={status} /></TableCell>
      <TableCell>
        <div>{row.test}</div>
        <div className="muted">
          <a href={`#services/${row.service}`}>{row.service}</a> · {row.kind} · run #{row.run_id} ·{" "}
          {row.run_version === null ? "a draft" : `v${row.run_version}`}{row.on_live_version ? " (running)" : row.live_version ? `, now v${row.live_version}` : ", not running"} · {when(row.run_at)}
        </div>
        {row.message && <div className="message">{row.message}</div>}
      </TableCell>
    </TableRow>
  );
}

function Pane({ node, data }: { node: Node; data: Coverage }) {
  const item = [...data.requirements, ...data.criteria].find((x) => x.code === node.code);
  return (
    <>
      <h2>{node.code} <Tag as="span" size="sm" type={TAGS[node.status]}>{LABELS[node.status]}</Tag></h2>
      <p>{node.name}</p>
      <p className="muted">
        <a href={`#requirements/${node.code}`}>Open in Requirements</a>
        {item?.release && ` · ${item.release}`}{item?.priority && ` · ${item.priority}`}
        {node.kind === "criterion" && data.criteria.find((c) => c.code === node.code)?.verifies.length ? ` · verifies ${data.criteria.find((c) => c.code === node.code)!.verifies.join(", ")}` : ""}
      </p>
      {node.kind === "requirement" && <p><Counts node={node} /></p>}
      <h3>{node.kind === "requirement" ? "Tests that name this requirement" : "Tests"}</h3>
      {node.tests.length ? (
        <Table size="sm" className="tests"><TableBody>{node.tests.map((t) => <TestRow key={`${t.service}/${t.kind}/${t.test}`} row={t} />)}</TableBody></Table>
      ) : (
        <p className="muted">
          {node.kind === "requirement" && node.children.length ? "None by name; see its criteria." : "No test names it."}
        </p>
      )}
    </>
  );
}

/** How well the requirements are tested. The view is kept in the address, after "?". */
export function Quality({ selected, params, refresh }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>(`${API}/releases`, refresh);
  const coverage = useApi<Coverage>(`${API}/test-coverage`, refresh);
  const [toggled, setToggled] = useState(new Set<string>());

  const set = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(changes).forEach(([key, value]) => (value ? next.set(key, value) : next.delete(key)));
    history.replaceState(null, "", `#quality/${selected ?? ""}?${next}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };
  const href = (code: string) => `#quality/${code}?${params}`;

  const narrowed = coverage.data
    ? filterCoverage(coverage.data, { module: params.get("module") ?? "", release: params.get("release") ?? "", priority: params.get("priority") ?? "", text: params.get("text") ?? "" })
    : undefined;
  const status = params.get("status") as Status | null;
  const full = narrowed ? buildCoverage(narrowed) : [];
  const tree = status ? filterByStatus(full, new Set([status])) : full;
  const filtering = FILTERS.some((key) => params.get(key));

  // Modules and requirements are open to start with; criteria are the leaves. A filtered tree shows what was kept.
  const defaultOpen = (node: Node) => node.kind !== "criterion" && (filtering || node.kind !== "requirement");
  const isOpen = (node: Node) => defaultOpen(node) !== toggled.has(node.id);
  const toggle = (node: Node) => {
    const next = new Set(toggled);
    if (!next.delete(node.id)) next.add(node.id);
    setToggled(next);
  };
  // Without this a changed filter would show the old choices of open and closed in a different tree.
  useEffect(() => setToggled(new Set()), [params.get("module"), params.get("release"), params.get("priority"), params.get("status"), params.get("text")]);

  const find = (nodes: Node[]): Node | undefined => {
    for (const node of nodes) {
      if (node.code === selected) return node;
      const below = find(node.children);
      if (below) return below;
    }
  };
  const chosen = selected ? find(tree) : undefined;

  const rows = (nodes: Node[], depth: number): React.ReactNode[] =>
    nodes.flatMap((node) => {
      const open = isOpen(node);
      const indent = { paddingLeft: `${0.4 + depth * 1.1}rem` };
      const twist = node.children.length ? (
        <button className="twist" aria-label={open ? "Close" : "Open"} aria-expanded={open} onClick={(e) => { e.stopPropagation(); toggle(node); }}>
          {open ? "▾" : "▸"}
        </button>
      ) : <span className="twist" />;
      const below = open ? rows(node.children, depth + 1) : [];
      if (!node.code) {
        return [
          <TableRow key={node.id} className="folder clickable" onClick={() => toggle(node)}>
            <TableCell style={indent}>{twist}<Mark status={node.status} /> {node.name} <Counts node={node} /></TableCell>
          </TableRow>,
          ...below,
        ];
      }
      return [
        <TableRow key={node.id} className={`clickable ${node.kind}`} isSelected={node.code === selected} onClick={() => (location.hash = href(node.code!))}>
          <TableCell style={indent}>
            {twist}<Mark status={node.status} /> <a href={href(node.code!)} onClick={(e) => e.stopPropagation()}>{node.code}</a> {node.name}
            {node.kind === "requirement" && <Counts node={node} />}
          </TableCell>
        </TableRow>,
        ...below,
      ];
    });

  const select = (key: string, label: string, all: string, options: [string, string][]) => (
    <Select id={`quality-${key}`} size="sm" labelText={label} hideLabel value={params.get(key) ?? ""} onChange={(e) => set({ [key]: e.target.value })}>
      <SelectItem value="" text={all} />
      {options.map(([value, text]) => <SelectItem key={value} value={value} text={text} />)}
    </Select>
  );
  const error = coverage.error ?? modules.error ?? releases.error;
  const ready = coverage.data && modules.data && releases.data && narrowed;
  const failures = coverage.data?.unattributed ?? [];

  return (
    <>
      {ready && <Tiles data={narrowed} />}
      <div className="filters">
        <ModuleSelect modules={modules.data ?? []} value={params.get("module") ?? ""} onChange={(code) => set({ module: code })} />
        {select("release", "Release", "All releases", [...(releases.data ?? []).map((r): [string, string] => [r.code, `${r.code} ${r.name}`]), ["none", "no release"]])}
        {select("priority", "Priority", "All priorities", [...PRIORITIES.map((p): [string, string] => [p, p]), ["none", "no priority"]])}
        {select("status", "Status", "All statuses", ORDER.map((s): [string, string] => [s, LABELS[s]]))}
        <Search size="sm" labelText="Search" placeholder="Search" value={params.get("text") ?? ""} onChange={(e) => set({ text: e.target.value })} />
      </div>
      <p className="muted">
        Read only. A test counts for a requirement when it names its code (<code>proves</code>); only a pass on the version now running is a pass.
        ✓ passed · ✗ failed · ▒ stale · · not run · ░ not covered · ○ no criteria.
      </p>
      {failures.length > 0 && (
        <p className="muted">
          {failures.length} failing {failures.length === 1 ? "test names" : "tests name"} no requirement:{" "}
          {failures.map((f) => `${f.service}: ${f.test}`).join("; ")}.
        </p>
      )}
      <div className="split tracker">
        <div className="pane">
          {!ready ? <Message error={error} /> : tree.length === 0 ? (
            <Message empty={filtering ? "Nothing matches." : "No requirements yet."} />
          ) : (
            <Table size="sm" className="tree quality"><TableBody>{rows(tree, 0)}</TableBody></Table>
          )}
        </div>
        <div className="pane detail">{chosen && narrowed ? <Pane key={chosen.id} node={chosen} data={narrowed} /> : <p className="muted">Select a requirement or criterion.</p>}</div>
      </div>
    </>
  );
}
