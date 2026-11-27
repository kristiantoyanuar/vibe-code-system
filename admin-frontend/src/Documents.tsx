import { useState } from "react";
import { type Document, type DocumentContent, type DocumentVersion, useApi } from "./api";
import { FlowView } from "./FlowView";
import { Message, when } from "./ui";

/** Data model or BPMN documents. A process is drawn; both show the text that was saved. */
export function Documents({ type, selected, refresh }: { type: "data_model" | "bpmn"; selected?: string; refresh: number }) {
  const tab = type === "bpmn" ? "processes" : "datamodel";
  const { data, error } = useApi<Document[]>("/api/definitions", refresh);
  if (!data) return <Message error={error} />;

  const documents = data.filter((document) => document.type === type);
  if (!documents.length) {
    return <Message empty={`No ${type === "bpmn" ? "processes" : "data model"} saved yet.`} />;
  }
  const name = documents.find((document) => document.name === selected)?.name ?? documents[0].name;

  return (
    <div className="split documents">
      <div className="pane">
        <ul>
          {documents.map((document) => (
            <li key={document.name}>
              <a href={`#${tab}/${document.name}`} className={document.name === name ? "selected" : ""}>
                {document.name}
              </a>{" "}
              <span className="muted">v{document.latest_version}</span>
            </li>
          ))}
        </ul>
      </div>
      <div className="pane detail">
        <Content key={name} path={`/api/definitions/${type}/${encodeURIComponent(name)}`} name={name} process={type === "bpmn"} refresh={refresh} />
      </div>
    </div>
  );
}

function Content({ path, name, process, refresh }: { path: string; name: string; process: boolean; refresh: number }) {
  const [version, setVersion] = useState<number | null>(null);
  const versions = useApi<DocumentVersion[]>(`${path}/versions`, refresh);
  const { data, error } = useApi<DocumentContent>(version ? `${path}?version=${version}` : path, refresh);
  if (!data) return <Message error={error} />;

  return (
    <>
      <h2>{name}</h2>
      <div className="filters">
        <select value={data.version} onChange={(e) => setVersion(Number(e.target.value))} aria-label="Version">
          {[...(versions.data ?? [data])].reverse().map((v) => (
            <option key={v.version} value={v.version}>v{v.version} · {when(v.created_at)}</option>
          ))}
        </select>
        <span className="muted">{data.note}</span>
      </div>
      {process ? (
        <>
          <FlowView name={name} version={data.version} refresh={refresh} />
          <details>
            <summary>Saved BPMN text</summary>
            <pre>{data.content}</pre>
          </details>
        </>
      ) : (
        <pre>{data.content}</pre>
      )}
    </>
  );
}
