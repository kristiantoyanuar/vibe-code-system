import { Search, Select, SelectItem, Tab, Table, TableBody, TableCell, TableRow, TabList, Tabs, Tag, Tile } from "@carbon/react";
import { useEffect, useState } from "react";
import { API, type Release, useApi } from "./api";
import { ModuleSelect, useModules } from "./modules";
import {
  allSuites, buildCoverage, subjectKey, testKey, subjectKind, failingSteps, filterByStatus, filterCoverage, filterSuites, groupFailures, groupSuites, historyLine, LABELS, ORDER,
  resultStatus, suiteOf, summarize,
  type Coverage, type Evidence, type Node, type Status, type Suite,
} from "./coverage";
import { PRIORITIES } from "./tree";
import { closeDetail, Drawer } from "./Drawer";
import { Chip, Info, Menu, Toolbar } from "./Toolbar";
import { Message, when } from "./ui";

const FILTERS = ["module", "release", "priority", "status", "text"];
export const MARKS: Record<Status, string> = { passed: "✓", failed: "✗", stale: "▒", notrun: "·", uncovered: "░", nocriteria: "○" };
export const TAGS: Record<Status, "green" | "red" | "warm-gray" | "gray" | "cool-gray" | "purple"> = {
  passed: "green", failed: "red", stale: "warm-gray", notrun: "gray", uncovered: "cool-gray", nocriteria: "purple",
};

type Props = { selected?: string; params: URLSearchParams; refresh: number };

export function Mark({ status }: { status: Status }) {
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

function Tiles({ data, unlinked }: { data: Coverage; unlinked: number }) {
  const s = summarize(data);
  const pct = (v: number | null) => (v === null ? "–" : `${v} %`);
  const tile = (label: string, value: string, note?: string, cls = "") => (
    <Tile className={`stat ${cls}`}><div className="label">{label}</div><div className="value">{value}</div><div className="note">{note ?? " "}</div></Tile>
  );
  return (
    <div className="stats">
      {tile("Criteria covered", pct(s.coveredPct), `${s.covered} / ${s.criteria}`)}
      {tile("Pass rate", pct(s.passRate), `${s.passed} / ${s.covered} covered`)}
      {/* A failed test is stored without its codes, so it can fail while no criterion does. */}
      {tile("Failing", `${unlinked} ${unlinked === 1 ? "test" : "tests"}`, `${s.failed} ${s.failed === 1 ? "criterion" : "criteria"}`, unlinked || s.failed ? "failed" : "")}
      {tile("Stale", String(s.stale), "run on an older version", s.stale ? "stale" : "")}
      {tile("Requirements without criteria", `${s.withoutCriteria} / ${s.requirements}`)}
    </div>
  );
}

/** What a scenario run did, step by step; the failing steps say why. Java tests keep no steps. */
export function Steps({ suite }: { suite: Pick<Suite, "steps" | "kind"> }) {
  const steps = suite.steps ?? [];
  if (!steps.length) return <p className="muted">{suite.kind === "java" ? "A Java test keeps no steps or log lines." : "No steps were kept for this run."}</p>;
  return (
    <ol className="steps">
      {steps.map((step) => (
        <li key={step.step} className={step.outcome}>
          <Mark status={step.outcome === "passed" ? "passed" : step.outcome === "skipped" || step.outcome === "blocked" ? "notrun" : "failed"} /> step {step.step}
          {step.what && <> {step.what}</>}
          {step.outcome === "blocked" && <span className="muted"> blocked (read only)</span>}
          {step.request && <> {step.request}{step.status !== undefined && ` -> ${step.status}`}</>}
          {step.query && <> query {step.query}</>}
          {step.as && <span className="muted"> as {step.as}</span>}
          {step.durationMs !== undefined && <span className="muted"> {step.durationMs} ms</span>}
          {step.failures?.map((f, i) => <div key={i} className="message">{f}</div>)}
          {step.message && step.outcome !== "passed" && <div className="message">{step.message}</div>}
        </li>
      ))}
    </ol>
  );
}

/** "#18 ✗ #17 ✓ #15 ✓", newest first. */
export function History({ suite }: { suite: Suite }) {
  return <p className="history" title="Recent runs of this test, newest first">{historyLine(suite.history) || "no earlier runs"}</p>;
}

/** The page of the service or of the screen. */
function Subject({ row }: { row: Pick<Evidence, "service" | "subject_kind"> }) {
  return subjectKind(row) === "screen" ? <>screen <a href={`#screens/${row.service}`}>{row.service}</a></> : <a href={`#services/${row.service}`}>{row.service}</a>;
}

/** Where a test ran and with what version. */
function Where({ row }: { row: Omit<Evidence, "code" | "proof"> }) {
  if (row.run_id === null || row.run_at === null) {
    return <><Subject row={row} /> · {row.kind} · stored, never run</>;
  }
  // The gate of a deploy runs before the version exists, so it has no version of its own: if its files are what runs,
  // it is the running version's.
  const version = row.run_version ?? (row.on_live_version ? row.live_version : null);
  return (
    <>
      <Subject row={row} /> · {row.kind} · run #{row.run_id}
      {row.run_source && ` (${row.run_source === "deploy" ? "deploy gate" : row.run_source})`} ·{" "}
      {version === null ? "a draft" : `v${version}`}{row.on_live_version ? " (running)" : row.live_version ? `, now v${row.live_version}` : ", not running"} · {when(row.run_at)}
    </>
  );
}

/** Where the tests of one node are, and what they said; a failure shows the step that broke and the recent runs. */
function TestRow({ row, suites }: { row: Evidence; suites: Suite[] }) {
  const suite = suiteOf(suites, row);
  const broken = failingSteps(suite?.steps ?? null);
  return (
    <TableRow>
      <TableCell><Mark status={resultStatus(row)} /></TableCell>
      <TableCell>
        <div>{row.test}</div>
        <div className="muted"><Where row={row} /></div>
        {row.message && <div className="message">{row.message}</div>}
        {broken.map((step) => (
          <div key={step.step} className="message">step {step.step}{step.what && ` ${step.what}`}{step.request && ` ${step.request}`}{step.status !== undefined && ` -> ${step.status}`}: {step.failures?.join("; ") ?? step.message ?? step.outcome}</div>
        ))}
        {suite && suite.history.length > 1 && <History suite={suite} />}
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
        <Table size="sm" className="tests"><TableBody>{node.tests.map((t) => <TestRow key={`${subjectKey(t)}/${t.kind}/${t.test}`} row={t} suites={data.suites} />)}</TableBody></Table>
      ) : (
        <p className="muted">
          {node.kind === "requirement" && node.children.length ? "None by name; see its criteria." : "No test names it."}
        </p>
      )}
    </>
  );
}

/** The detail of one test: its latest result, steps and recent runs. */
function SuitePane({ suite, status }: { suite: Suite; status: Status }) {
  return (
    <>
      <h2>{suite.test} <Tag as="span" size="sm" type={TAGS[status]}>{LABELS[status]}</Tag></h2>
      <p className="muted"><Where row={suite} />{suite.run_id !== null && ` · ${suite.duration_ms} ms`}</p>
      {suite.message && <p className="message">{suite.message}</p>}
      <h3>Proves</h3>
      {suite.proves.length ? (
        <p>{suite.proves.map((code, i) => <span key={code}>{i > 0 && ", "}<a href={`#quality/${code}`}>{code}</a></span>)}</p>
      ) : (
        <p className="muted">{suite.outcome === "passed" ? "It names no requirement." : "A test that did not pass is stored without the codes it names."}</p>
      )}
      {suite.run_id === null ? (
        <p className="muted">This stored scenario has no result yet. It runs with {subjectKind(suite) === "screen" ? "screen_test" : "service_test"} and as the gate of a deploy.</p>
      ) : (
        <>
          <h3>Steps of the last run</h3>
          <Steps suite={suite} />
          <h3>Recent runs</h3>
          <History suite={suite} />
        </>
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
  const failures = coverage.data?.unattributed ?? [];
  // A link to the failures of a box that has none left shows the requirements.
  const view = params.get("view") === "suite" ? "suite" : params.get("view") === "failures" && failures.length ? "failures" : "";
  const bySuite = view === "suite";
  const byFailure = view === "failures";
  const kept = new Set(narrowed ? [...narrowed.criteria, ...narrowed.requirements].map((x) => x.code) : []);
  const groups = groupSuites(narrowed ? filterSuites(allSuites(narrowed), kept, { module: params.get("module") ?? "", release: params.get("release") ?? "", priority: params.get("priority") ?? "", text: params.get("text") ?? "", status }) : []);
  const openTest = params.get("test");
  const failureGroups = coverage.data ? groupFailures(coverage.data, params.get("text") ?? "") : [];
  const listed = byFailure
    ? failureGroups.flatMap((g) => g.tests).map((suite) => ({ suite, status: resultStatus(suite) }))
    : groups.flatMap((g) => g.tests);
  const chosenTest = listed.find((t) => testKey(t.suite) === openTest);
  const [openGroups, setOpenGroups] = useState(new Set<string>());
  // Closed to start with; a search opens what it found.
  const groupOpen = (name: string) => !!params.get("text") || openGroups.has(name);
  const toggleGroup = (name: string) => {
    const next = new Set(openGroups);
    if (!next.delete(name)) next.add(name);
    setOpenGroups(next);
  };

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

  const select = (key: string, label: string, all: string, options: [string, string][], inPanel = false) => (
    <Select id={`quality-${key}`} size="sm" labelText={label} hideLabel={!inPanel} value={params.get(key) ?? ""} onChange={(e) => set({ [key]: e.target.value })}>
      <SelectItem value="" text={all} />
      {options.map(([value, text]) => <SelectItem key={value} value={value} text={text} />)}
    </Select>
  );
  const error = coverage.error ?? modules.error ?? releases.error;
  const ready = coverage.data && modules.data && releases.data && narrowed;
  const views = ["", "suite", ...(failures.length ? ["failures"] : [])];

  return (
    <>
      {ready && <Tiles data={narrowed} unlinked={failures.length} />}
      {ready && <Spread counts={summarize(narrowed)} total={summarize(narrowed).criteria} />}
      <Tabs selectedIndex={views.indexOf(view)} onChange={({ selectedIndex }) => set({ view: views[selectedIndex], test: "" })}>
        <TabList className="coverage-tabs" aria-label="Views of coverage" size="sm">
          <Tab>By requirement</Tab>
          <Tab>By screen or service</Tab>
          {failures.length > 0 ? <Tab>Unlinked failures ({failures.length})</Tab> : <></>}
        </TabList>
      </Tabs>
      <Toolbar>
        <Search size="sm" labelText="Search" placeholder="Search" value={params.get("text") ?? ""} onChange={(e) => set({ text: e.target.value })} />
        {!byFailure && (
          <>
            <ModuleSelect modules={modules.data ?? []} value={params.get("module") ?? ""} onChange={(code) => set({ module: code })} />
            {select("release", "Release", "Releases", [...(releases.data ?? []).map((r): [string, string] => [r.code, `${r.code} ${r.name}`]), ["none", "no release"]])}
            {select("priority", "Priority", "Priorities", [...PRIORITIES.map((p): [string, string] => [p, p]), ["none", "no priority"]])}
            <Menu label="More filters" kind="filters" count={status ? 1 : 0}>
              {select("status", "Status", "All statuses", ORDER.map((s): [string, string] => [s, LABELS[s]]), true)}
            </Menu>
            {status && <Chip text={LABELS[status]} onClear={() => set({ status: "" })} />}
          </>
        )}
        <span className="grow">
          <Info label="How tests are counted">
            Read only. A test counts for a requirement when it names its code (<code>proves</code>); only a pass on the version now running is a pass.
            <br />✓ passed · ✗ failed · ▒ stale · · not run · ░ not covered · ○ no criteria.
          </Info>
        </span>
      </Toolbar>
      <div className="split tracker single">
        <div className="pane">
          {!ready ? <Message error={error} /> : byFailure ? (
            <>
              <p className="muted">These tests failed, so no requirement is recorded for them. Module, release and priority do not apply.</p>
              {failureGroups.length === 0 ? <Message empty="Nothing matches." /> : (
                <Table size="sm" className="tree quality"><TableBody>
                  {failureGroups.flatMap((group) => [
                    <TableRow key={group.name} className="folder clickable" onClick={() => toggleGroup(group.name)}>
                      <TableCell>
                        <button className="twist" aria-label={`${groupOpen(group.name) ? "Close" : "Open"} ${group.name}`} aria-expanded={groupOpen(group.name)}
                          onClick={(e) => { e.stopPropagation(); toggleGroup(group.name); }}>
                          {groupOpen(group.name) ? "▾" : "▸"}
                        </button>
                        {group.name} <span className="rollup">{group.tests.length} failing</span>
                      </TableCell>
                    </TableRow>,
                    ...(groupOpen(group.name) ? group.tests : []).map((suite) => (
                      <TableRow key={testKey(suite)} className="clickable" isSelected={testKey(suite) === openTest} onClick={() => set({ test: testKey(suite) })}>
                        <TableCell style={{ paddingLeft: "1.5rem" }}>
                          <Mark status={resultStatus(suite)} />{" "}
                          <button className="link" onClick={(e) => { e.stopPropagation(); set({ test: testKey(suite) }); }}>
                            {subjectKind(suite) === "screen" ? `${suite.service}: ${suite.test}` : suite.test}
                          </button>
                        </TableCell>
                      </TableRow>
                    )),
                  ])}
                </TableBody></Table>
              )}
            </>
          ) : bySuite ? (
            groups.length === 0 ? <Message empty={filtering ? "Nothing matches." : "No test has run yet."} /> : (
              <Table size="sm" className="tree quality"><TableBody>
                {groups.flatMap((group) => [
                  <TableRow key={subjectKey(group)} className="folder">
                    <TableCell><Mark status={group.status} /> {group.subject_kind === "screen" ? `screen ${group.service}` : group.service} <span className="rollup">{group.live_version ? `v${group.live_version} running` : "not running"}</span></TableCell>
                  </TableRow>,
                  ...group.tests.map(({ suite, status: st }) => (
                    <TableRow key={testKey(suite)} className="clickable" isSelected={testKey(suite) === openTest} onClick={() => set({ test: testKey(suite) })}>
                      <TableCell style={{ paddingLeft: "1.5rem" }}>
                        <Mark status={st} /> {suite.test} <span className="rollup">{suite.kind}</span>
                        <div className="muted">{suite.proves.length ? `proves ${suite.proves.join(", ")}` : "names no requirement"}</div>
                      </TableCell>
                    </TableRow>
                  )),
                ])}
              </TableBody></Table>
            )
          ) : tree.length === 0 ? (
            <Message empty={filtering ? "Nothing matches." : "No requirements yet."} />
          ) : (
            <Table size="sm" className="tree quality"><TableBody>{rows(tree, 0)}</TableBody></Table>
          )}
        </div>
        <Drawer open={view ? !!chosenTest : !!(chosen && narrowed)} label={view ? "Test" : "Requirement"}
          onClose={() => (view ? set({ test: "" }) : closeDetail())}>
          {view
            ? chosenTest && <SuitePane key={openTest} suite={chosenTest.suite} status={chosenTest.status} />
            : chosen && narrowed && <Pane key={chosen.id} node={chosen} data={narrowed} />}
        </Drawer>
      </div>
    </>
  );
}
