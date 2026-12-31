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
};
type RunDetail = Omit<Run, "skipped"> & {
  duration_ms: number;
  results: { name: string; kind: string; outcome: string; message: string | null; adhoc: boolean; duration_ms: number; proves: string[]; steps: Step[] | null }[];
};

type Props = { selected?: string; refresh: number };

const who = (run: Pick<Run, "source" | "started_by">) =>
  run.source === "deploy" ? "deploy" : `${run.source}${run.started_by ? ` by ${run.started_by}` : ""}`;

export const mark = (outcome: string) => (outcome === "passed" ? "passed" : outcome === "skipped" ? "notrun" : "failed");

function RunPane({ id, refresh }: { id: string; refresh: number }) {
  const { data, error } = useApi<RunDetail>(`${API}/test-runs/${encodeURIComponent(id)}`, refresh);
  if (!data) return <Message error={error} />;
  return (
    <>
      <h2>Run #{data.id} <Tag as="span" size="sm" type={data.outcome === "passed" ? "green" : "red"}>{data.outcome}</Tag></h2>
      <p className="muted">
        {subjectLink(data.subject_kind, data.subject)} · {data.version === null ? "a draft" : `v${data.version}`} · {who(data)} ·{" "}
        {when(data.created_at)} · {data.duration_ms} ms
      </p>
      <ul>
        {data.results.map((r) => (
          <li key={`${r.kind}/${r.name}`}>
            <Mark status={mark(r.outcome)} /> {r.name} <span className="muted">{r.kind} · {r.outcome}</span>
            {r.adhoc && <> <Tag as="span" size="sm" type="warm-gray">ad hoc</Tag></>}
            {r.message && <div className="message">{r.message}</div>}
            {r.outcome !== "passed" && r.steps && <Steps suite={{ steps: r.steps, kind: r.kind }} />}
          </li>
        ))}
      </ul>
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
                  <TableCell><Mark status={mark(r.outcome)} /> <a href={`#runs/${r.id}`}>#{r.id}</a></TableCell>
                  <TableCell>{when(r.created_at)}</TableCell>
                  <TableCell>{who(r)}</TableCell>
                  <TableCell>{r.subject_kind} {r.subject}</TableCell>
                  <TableCell>{r.passed}</TableCell>
                  <TableCell>{r.failed - r.skipped}</TableCell>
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
