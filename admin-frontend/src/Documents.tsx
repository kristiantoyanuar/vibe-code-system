import { Select, SelectItem } from "@carbon/react";
import { useState } from "react";
import { API, type Document, type DocumentContent, type DocumentVersion, useApi } from "./api";
import { FlowView } from "./FlowView";
import { closeDetail, Drawer } from "./Drawer";
import { Implements } from "./Implementations";
import { Message, when } from "./ui";

/** The saved processes: each is drawn, with the saved text below. */
export function Documents({ selected, refresh }: { selected?: string; refresh: number }) {
  const { data, error } = useApi<Document[]>(`${API}/definitions`, refresh);
  if (!data) return <Message error={error} />;

  const documents = data;
  if (!documents.length) {
    return <Message empty="No processes saved yet." />;
  }
  const name = documents.find((document) => document.name === selected)?.name;

  return (
    <div className="split documents single">
      <div className="pane">
        <ul className="objects">
          {documents.map((document) => (
            <li key={document.name}>
              <a href={`#processes/${document.name}`} className={document.name === name ? "selected" : ""}>
                {document.name}
              </a>{" "}
              <span className="muted">v{document.latest_version}</span>
            </li>
          ))}
        </ul>
      </div>
      <Drawer open={!!name} onClose={() => closeDetail()} label="Process">
        {name && <Content key={name} path={`${API}/definitions/bpmn/${encodeURIComponent(name)}`} name={name} refresh={refresh} />}
      </Drawer>
    </div>
  );
}

function Content({ path, name, refresh }: { path: string; name: string; refresh: number }) {
  const [version, setVersion] = useState<number | null>(null);
  const versions = useApi<DocumentVersion[]>(`${path}/versions`, refresh);
  const { data, error } = useApi<DocumentContent>(version ? `${path}?version=${version}` : path, refresh);
  if (!data) return <Message error={error} />;

  return (
    <>
      <h2>{name}</h2>
      <div className="filters">
        <Select id="process-version" size="sm" labelText="Version" hideLabel value={data.version}
          onChange={(e) => setVersion(Number(e.target.value))}>
          {[...(versions.data ?? [data])].reverse().map((v) => (
            <SelectItem key={v.version} value={v.version} text={`v${v.version} · ${when(v.created_at)}`} />
          ))}
        </Select>
        <span className="muted">{data.note}</span>
      </div>
      <Implements kind="process" name={name} version={data.version} refresh={refresh} />
      <FlowView name={name} version={data.version} refresh={refresh} />
      <details>
        <summary>Saved BPMN text</summary>
        <pre>{data.content}</pre>
      </details>
    </>
  );
}
