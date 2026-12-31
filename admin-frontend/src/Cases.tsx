import { Search, Select, SelectItem, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tag } from "@carbon/react";
import { API, type Release, useApi } from "./api";
import { LABELS, type Coverage, type Status } from "./coverage";
import { closeDetail, Drawer } from "./Drawer";
import { ModuleSelect, useModules } from "./modules";
import { Mark, TAGS } from "./Quality";
import { filterCases, type TestCase } from "./testRules";
import { Toolbar } from "./Toolbar";
import { Message, when } from "./ui";

type Cases = { cases: TestCase[]; errors: { subject: string; version: number; error: string }[] };
type CaseDetail = {
  id: number;
  subject_kind: "service" | "screen";
  subject: string;
  kind: string;
  locator: string;
  current: TestCase | null;
  revisions: { revision: number; name: string; proves: string[]; requirementVersions: Record<string, number>; artifactVersion: number; created_at: string }[];
  results: { run_id: number; outcome: string; message: string | null; adhoc: boolean; source: string; run_at: string; run_version: number | null; revision: number | null }[];
};

type Props = { selected?: string; params: URLSearchParams; refresh: number };

export const subjectLink = (kind: string, subject: string) => (
  <a href={`#${kind === "screen" ? "screens" : "services"}/${subject}`}>{kind} {subject}</a>
);

const Codes = ({ codes }: { codes: string[] }) => (
  <>
    {codes.map((code, i) => <span key={code}>{i > 0 && ", "}<a href={`#requirements/${code}`}>{code}</a></span>)}
    {!codes.length && <span className="muted">none named</span>}
  </>
);

function CasePane({ id, refresh }: { id: string; refresh: number }) {
  const { data, error } = useApi<CaseDetail>(`${API}/test-cases/${encodeURIComponent(id)}`, refresh);
  if (!data) return <Message error={error} />;
  return (
    <>
      <h2>
        {data.current?.name ?? data.revisions[0]?.name}{" "}
        {data.current ? <Tag as="span" size="sm" type={TAGS[data.current.status]}>{LABELS[data.current.status]}</Tag> : <Tag as="span" size="sm">no longer running</Tag>}
      </h2>
      <p className="muted">
        Case {data.id} · {subjectLink(data.subject_kind, data.subject)} · {data.kind} · <code>{data.locator}</code>
      </p>
      <h3>Proves</h3>
      <p><Codes codes={data.current?.proves ?? data.revisions[0]?.proves ?? []} /></p>
      <h3>Revisions</h3>
      <ul>
        {data.revisions.map((r) => (
          <li key={r.revision}>
            Revision {r.revision}, from version {r.artifactVersion}, {when(r.created_at)}
            {Object.keys(r.requirementVersions).length > 0 && (
              <span className="muted"> · {Object.entries(r.requirementVersions).map(([code, v]) => `${code} v${v}`).join(", ")}</span>
            )}
          </li>
        ))}
      </ul>
      <h3>Latest results</h3>
      {!data.results.length && <p className="muted">It has never run.</p>}
      <ul>
        {data.results.map((r) => (
          <li key={r.run_id}>
            <a href={`#runs/${r.run_id}`}>#{r.run_id}</a> {r.outcome} · {r.source === "deploy" ? "deploy gate" : r.source}
            {" "}· {r.revision === null ? "revision unverified" : `revision ${r.revision}`} · {when(r.run_at)}
            {r.adhoc && <> <Tag as="span" size="sm" type="warm-gray">ad hoc, not evidence</Tag></>}
            {r.message && <div className="message">{r.message}</div>}
          </li>
        ))}
      </ul>
    </>
  );
}

/** Every stored scenario and Java test of what runs, including those never run. */
export function Cases({ selected, params, refresh }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>(`${API}/releases`, refresh);
  const coverage = useApi<Coverage>(`${API}/test-coverage`, refresh);
  const found = useApi<Cases>(`${API}/test-cases`, refresh);

  const set = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    history.replaceState(null, "", `#cases${selected ? `/${selected}` : ""}${next.size ? `?${next}` : ""}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };
  const get = (key: string) => params.get(key) ?? "";
  const select = (key: string, label: string, all: string, options: [string, string][]) => (
    <Select id={`cases-${key}`} size="sm" labelText={label} hideLabel value={get(key)} onChange={(e) => set(key, e.target.value)}>
      <SelectItem value="" text={all} />
      {options.map(([value, text]) => <SelectItem key={value} value={value} text={text} />)}
    </Select>
  );

  const error = found.error ?? coverage.error ?? modules.error ?? releases.error;
  const ready = found.data && coverage.data && modules.data && releases.data;
  const shown = ready
    ? filterCases(found.data!.cases, coverage.data!, {
        text: get("text"), module: get("module"), release: get("release"), status: get("status"), kind: get("kind"), code: get("code"),
      })
    : [];
  const statuses: Status[] = ["passed", "failed", "stale", "notrun"];

  return (
    <>
      <Toolbar>
        <Search size="sm" labelText="Search" placeholder="Search" value={get("text")} onChange={(e) => set("text", e.target.value)} />
        <ModuleSelect modules={modules.data ?? []} value={get("module")} onChange={(code) => set("module", code)} />
        {select("release", "Release", "Releases", [...(releases.data ?? []).map((r): [string, string] => [r.code, `${r.code} ${r.name}`]), ["none", "no release"]])}
        {select("status", "Status", "Statuses", statuses.map((s): [string, string] => [s, LABELS[s]]))}
        {select("kind", "Kind", "Kinds", [["scenario", "Scenario"], ["java", "Java test"]])}
        {get("code") && <Tag type="blue" filter onClose={() => set("code", "")}>{get("code")}</Tag>}
      </Toolbar>
      {found.data?.errors.map((e) => <p key={e.subject} className="message">{e.subject} v{e.version}: {e.error}</p>)}
      <div className="split tracker single">
        <div className="pane">
          {!ready ? <Message error={error} /> : !shown.length ? (
            <Message empty={found.data!.cases.length ? "Nothing matches." : "No test cases in anything that runs yet."} />
          ) : (
            <Table size="sm">
              <TableHead><TableRow>{["", "Case", "Belongs to", "Proves", "Last run"].map((h) => <TableHeader key={h}>{h}</TableHeader>)}</TableRow></TableHead>
              <TableBody>
                {shown.map((c) => (
                  <TableRow key={c.id} className="clickable" isSelected={String(c.id) === selected}
                    onClick={() => (location.hash = `#cases/${c.id}${params.size ? `?${params}` : ""}`)}>
                    <TableCell><Mark status={c.status} /></TableCell>
                    <TableCell>{c.name} <span className="muted">{c.kind}</span></TableCell>
                    <TableCell>{c.subject_kind} {c.subject}</TableCell>
                    <TableCell>{c.proves.join(", ")}</TableCell>
                    <TableCell>{c.run_id === null ? "never" : `#${c.run_id}`}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </div>
        <Drawer open={!!selected} label="Test case" onClose={() => closeDetail()}>
          {selected && <CasePane key={selected} id={selected} refresh={refresh} />}
        </Drawer>
      </div>
    </>
  );
}
