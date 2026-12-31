import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tag } from "@carbon/react";
import { API, useApi } from "./api";
import { subjectLink } from "./Cases";
import type { Step } from "./coverage";
import { closeDetail, Drawer } from "./Drawer";
import { Mark, Steps } from "./Quality";
import { Message, when } from "./ui";

type Run = {
  id: number;
  created_at: string;
  source: string;
  started_by: string | null;
  outcome: string;
  passed: number;
  failed: number;
  skipped: number;
  subject: string;
  subject_kind: string;
  version: number | null;
  state?: string;
};
type Result = { name: string; kind: string; outcome: string; message: string | null; adhoc: boolean; duration_ms: number; proves: string[]; steps: Step[] | null };
type Single = Omit<Run, "skipped"> & { duration_ms: number; results: Result[] };
/** A run of a suite, a requirement or a release: its own counts and one child run for each service or screen. */
type Batch = {
  id: number;
  target_kind: string;
  target: string;
  suiteRevision: number | null;
  state: string;
  outcome: string | null;
  passed: number;
  failed: number;
  skipped: number;
  started_by: string | null;
  retryOf: number | null;
  created_at: string;
  manifest: { caseId: number; subject: string; name: string; version: number | null; problem: string | null }[];
  uncovered: string[];
  problems: string[];
  children: Single[];
};

type Props = { selected?: string; refresh: number };

const who = (run: Pick<Run, "source" | "started_by">) =>
  run.source === "deploy" ? "deploy" : `${run.source}${run.started_by ? ` by ${run.started_by}` : ""}`;

export const mark = (outcome: string) => (outcome === "passed" ? "passed" : outcome === "skipped" ? "notrun" : "failed");

const Outcome = ({ value }: { value: string }) => (
  <Tag as="span" size="sm" type={value === "passed" ? "green" : value === "failed" || value === "timed out" ? "red" : "gray"}>{value}</Tag>
);

const Results = ({ results }: { results: Result[] }) => (
  <ul>
    {results.map((r) => (
      <li key={`${r.kind}/${r.name}`}>
        <Mark status={mark(r.outcome)} /> {r.name} <span className="muted">{r.kind} · {r.outcome}</span>
        {r.adhoc && <> <Tag as="span" size="sm" type="warm-gray">ad hoc</Tag></>}
        {r.message && <div className="message">{r.message}</div>}
        {r.outcome !== "passed" && r.steps && <Steps suite={{ steps: r.steps, kind: r.kind }} />}
      </li>
    ))}
  </ul>
);

function BatchPane({ run }: { run: Batch }) {
  return (
    <>
      <h2>Run #{run.id} <Outcome value={run.outcome ?? run.state} /></h2>
      <p className="muted">
        {run.target_kind} {run.target}{run.suiteRevision !== null && ` revision ${run.suiteRevision}`} · {who({ source: "manual", started_by: run.started_by })} ·{" "}
        {when(run.created_at)}
        {run.retryOf !== null && <> · repeats <a href={`#runs/${run.retryOf}`}>#{run.retryOf}</a></>}
      </p>
      <p>{run.manifest.length} {run.manifest.length === 1 ? "case" : "cases"}: {run.passed} passed, {run.failed} failed, {run.skipped} skipped or not run</p>
      {run.problems.map((p) => <p key={p} className="message">{p}</p>)}
      {run.uncovered.length > 0 && (
        <p>
          No case names: {run.uncovered.map((c, i) => <span key={c}>{i > 0 && ", "}<a href={`#requirements/${c}`}>{c}</a></span>)}
        </p>
      )}
      {run.children.map((child) => (
        <section key={child.id}>
          <h3>{subjectLink(child.subject_kind, child.subject)} {child.version !== null && `v${child.version}`} <span className="muted">run #{child.id}</span></h3>
          <Results results={child.results} />
        </section>
      ))}
    </>
  );
}

function RunPane({ id, refresh }: { id: string; refresh: number }) {
  const { data, error } = useApi<Single | Batch>(`${API}/test-runs/${encodeURIComponent(id)}`, refresh);
  if (!data) return <Message error={error} />;
  if ("manifest" in data) return <BatchPane run={data} />;
  return (
    <>
      <h2>Run #{data.id} <Outcome value={data.outcome} /></h2>
      <p className="muted">
        {subjectLink(data.subject_kind, data.subject)} · {data.version === null ? "a draft" : `v${data.version}`} · {who(data)} ·{" "}
        {when(data.created_at)} · {data.duration_ms} ms
      </p>
      <Results results={data.results} />
    </>
  );
}

/** Every run, newest first; the drawer shows what failed and what was tested. */
export function Runs({ selected, refresh }: Props) {
  const { data, error } = useApi<Run[]>(`${API}/test-runs?limit=200`, refresh);
  return (
    <div className="split tracker single">
      <div className="pane">
        {!data ? <Message error={error} /> : !data.length ? <Message empty="No test has run yet." /> : (
          <Table size="sm">
            <TableHead><TableRow>{["Run", "When", "Source", "Target", "Passed", "Failed", "Skipped"].map((h) => <TableHeader key={h}>{h}</TableHeader>)}</TableRow></TableHead>
            <TableBody>
              {data.map((r) => (
                <TableRow key={r.id} className="clickable" isSelected={String(r.id) === selected} onClick={() => (location.hash = `#runs/${r.id}`)}>
                  <TableCell><Mark status={mark(r.outcome ?? "skipped")} /> <a href={`#runs/${r.id}`}>#{r.id}</a></TableCell>
                  <TableCell>{when(r.created_at)}</TableCell>
                  <TableCell>{who(r)}</TableCell>
                  <TableCell>{r.subject_kind} {r.subject}</TableCell>
                  <TableCell>{r.passed}</TableCell>
                  <TableCell>{r.failed}</TableCell>
                  <TableCell>{r.skipped}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </div>
      <Drawer open={!!selected} label="Test run" onClose={() => closeDetail()}>
        {selected && <RunPane key={selected} id={selected} refresh={refresh} />}
      </Drawer>
    </div>
  );
}
