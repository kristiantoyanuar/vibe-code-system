import { CodeSnippet, Search, Select, SelectItem, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tag } from "@carbon/react";
import { useState } from "react";
import { API, type GitCommit, type GitContent, useApi } from "./api";
import { closeDetail, Drawer } from "./Drawer";
import { DiffLines } from "./FileDiff";
import { Message } from "./ui";

type Props = { selected?: string; params: URLSearchParams; refresh: number };

const CHANGE: Record<string, [string, "green" | "blue" | "red"]> = { A: ["added", "green"], M: ["changed", "blue"], D: ["removed", "red"] };

/** Above this many files a commit's files start closed, so that the page stays quick to read. */
const OPEN = 3;

const time = (seconds: number) => new Date(seconds * 1000).toLocaleString();

/** The Git copy of what is built: every publish as a commit, and the lines it changed. */
export function GitTab({ selected, params, refresh }: Props) {
  const { data, error } = useApi<GitCommit[]>(`${API}/git/commits`, refresh);
  if (!data) return <Message error={error} />;
  if (!data.length) return <Message empty="Nothing is published yet. Commits appear here after a deploy, a saved process or a migration." />;

  const what = params.get("what") ?? "";
  const text = (params.get("text") ?? "").trim().toLowerCase();
  // A requirement code matches whole, so that FR-1 does not find FR-10. Other words match the title and note.
  const code = /^[a-z]+-\d+$/.test(text);
  const shown = data.filter(
    (c) => (!what || c.subject === what) &&
      (!text || (code ? c.codes.some((found) => found.toLowerCase() === text) : `${c.title} ${c.note}`.toLowerCase().includes(text))),
  );
  const commit = shown.find((c) => c.id === selected);

  const href = (id: string, query = params) => `#git/${id}${query.size ? `?${query}` : ""}`;
  const set = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    history.replaceState(null, "", href(selected ?? "", next));
    dispatchEvent(new HashChangeEvent("hashchange"));
  };

  return (
    <>
      <p className="muted">
        A read-only Git copy of what is built, one commit per publish. To use it on this machine:
      </p>
      <div className="clone">
        <CodeSnippet type="single" feedback="Copied" aria-label="Clone command">
          {`git clone ${location.origin}/git/app.git`}
        </CodeSnippet>
      </div>
      <div className="filters">
        <Select id="git-what" size="sm" labelText="What was published" hideLabel value={what} onChange={(e) => set("what", e.target.value)}>
          <SelectItem value="" text="Everything" />
          {[...new Set(data.map((c) => c.subject))].sort().map((s) => <SelectItem key={s} value={s} text={s} />)}
        </Select>
        <Search size="sm" labelText="Requirement code or words" placeholder="Requirement code or words" value={params.get("text") ?? ""}
          onChange={(e) => set("text", e.target.value)} />
        <span className="muted">{shown.length} of {data.length} commits</span>
      </div>

      {shown.length === 0 ? (
        <p className="muted">No commit matches.</p>
      ) : (
        <div className="split git single">
          <div className="pane">
            <Table size="sm">
              <TableHead>
                <TableRow><TableHeader>Published</TableHeader><TableHeader>Commit</TableHeader></TableRow>
              </TableHead>
              <TableBody>
                {shown.map((c) => (
                  <TableRow key={c.id} className="clickable" isSelected={c.id === commit?.id} onClick={() => (location.hash = href(c.id))}>
                    <TableCell className="date">{time(c.at)}</TableCell>
                    <TableCell><a href={href(c.id)} aria-current={c.id === commit?.id}>{c.title}</a></TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
          <Drawer open={!!commit} onClose={() => closeDetail()} label="Commit">
            {commit && <Commit key={commit.id} commit={commit} refresh={refresh} />}
          </Drawer>
        </div>
      )}
    </>
  );
}

function Commit({ commit, refresh }: { commit: GitCommit; refresh: number }) {
  const { data, error } = useApi<GitContent[]>(`${API}/git/commits/${commit.id}`, refresh);

  return (
    <>
      <h2>{commit.title}</h2>
      <p className="muted">{commit.id.slice(0, 7)} · {time(commit.at)}</p>
      {commit.note && <p className="text">{commit.note}</p>}
      {commit.codes.length > 0 && (
        <p className="codes">
          Implements:{" "}
          {commit.codes.map((code) => <Tag as="a" key={code} size="sm" type="blue" href={`#requirements/${code}`}>{code}</Tag>)}
        </p>
      )}
      <h3>Files ({commit.files.length})</h3>
      {!data ? (
        <Message error={error} />
      ) : (
        data.map((file) => <File key={file.path} file={file} open={data.length <= OPEN} />)
      )}
    </>
  );
}

function File({ file, open }: { file: GitContent; open: boolean }) {
  const [label, colour] = CHANGE[file.change] ?? CHANGE.M;
  const [shown, setShown] = useState(open);
  return (
    // The lines are compared only once the file is open.
    <details open={shown} onToggle={(e) => setShown(e.currentTarget.open)}>
      <summary><code>{file.path}</code> <Tag as="span" size="sm" type={colour}>{label}</Tag></summary>
      {shown && <DiffLines before={file.before} after={file.after} />}
    </details>
  );
}
