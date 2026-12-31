import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tag, Toggle } from "@carbon/react";
import { useState } from "react";
import { API, useApi } from "./api";
import { subjectLink } from "./Cases";
import { closeDetail, Drawer } from "./Drawer";
import { Toolbar } from "./Toolbar";
import { Message, when } from "./ui";

type Suite = { id: number; name: string; purpose: string; cases: number; draftRevision: number; revision: number | null; archivedAt: string | null; archiveReason: string | null };
type Case = { caseId: number; subject_kind: string; subject: string; kind: string; name: string; revision: number };
type SuiteDetail = Omit<Suite, "cases" | "revision"> & {
  cases: Case[];
  revisions: { revision: number; name: string; purpose: string; created_at: string; cases: Case[] }[];
};

const Members = ({ cases }: { cases: Case[] }) => (
  <ol>
    {cases.map((c) => (
      <li key={c.caseId}>
        <a href={`#cases/${c.caseId}`}>{c.name}</a> <span className="muted">{subjectLink(c.subject_kind, c.subject)} · revision {c.revision}</span>
      </li>
    ))}
  </ol>
);

function SuitePane({ id, refresh }: { id: string; refresh: number }) {
  const { data, error } = useApi<SuiteDetail>(`${API}/test-suites/${encodeURIComponent(id)}`, refresh);
  if (!data) return <Message error={error} />;
  return (
    <>
      <h2>{data.name} {data.archivedAt && <Tag as="span" size="sm">archived</Tag>}</h2>
      <p>{data.purpose}</p>
      {data.archiveReason && <p className="muted">Archived: {data.archiveReason}</p>}
      <h3>Draft <span className="muted">revision {data.draftRevision}</span></h3>
      {data.cases.length ? <Members cases={data.cases} /> : <p className="muted">No cases yet.</p>}
      <h3>Published</h3>
      {!data.revisions.length && <p className="muted">Not published: it cannot be run yet.</p>}
      {data.revisions.map((r) => (
        <details key={r.revision} open={r.revision === data.revisions[0].revision}>
          <summary>Revision {r.revision}, {when(r.created_at)}, {r.cases.length} {r.cases.length === 1 ? "case" : "cases"}</summary>
          <Members cases={r.cases} />
        </details>
      ))}
    </>
  );
}

/** Named, ordered lists of cases. They are saved and run through MCP; this page shows them. */
export function Suites({ selected, refresh }: { selected?: string; refresh: number }) {
  const [archived, setArchived] = useState(false);
  const { data, error } = useApi<Suite[]>(`${API}/test-suites?archived=${archived}`, refresh);
  return (
    <>
      <Toolbar>
        <Toggle id="suites-archived" size="sm" aria-label="Show archived" labelA="Archived hidden" labelB="Archived shown" toggled={archived} onToggle={setArchived} />
      </Toolbar>
      <div className="split tracker single">
        <div className="pane">
          {!data ? <Message error={error} /> : !data.length ? <Message empty="No suites yet. They are saved with test_suite_save and run with test_run_start." /> : (
            <Table size="sm">
              <TableHead><TableRow>{["Suite", "Purpose", "Cases", "Published"].map((h) => <TableHeader key={h}>{h}</TableHeader>)}</TableRow></TableHead>
              <TableBody>
                {data.map((s) => (
                  <TableRow key={s.id} className="clickable" isSelected={String(s.id) === selected} onClick={() => (location.hash = `#suites/${s.id}`)}>
                    <TableCell><a href={`#suites/${s.id}`}>{s.name}</a> {s.archivedAt && <Tag as="span" size="sm">archived</Tag>}</TableCell>
                    <TableCell>{s.purpose}</TableCell>
                    <TableCell>{s.cases}</TableCell>
                    <TableCell>{s.revision === null ? "no" : `revision ${s.revision}`}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </div>
        <Drawer open={!!selected} label="Suite" onClose={() => closeDetail()}>
          {selected && <SuitePane key={selected} id={selected} refresh={refresh} />}
        </Drawer>
      </div>
    </>
  );
}
