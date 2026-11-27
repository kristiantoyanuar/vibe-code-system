import { type Service, type ServiceDetail, useApi } from "./api";
import { Markdown } from "./Markdown";
import { Message, when } from "./ui";

/** The services: what each is for, what it offers and its code, for the running version or the draft. */
export function Services({ selected, params, refresh }: { selected?: string; params: URLSearchParams; refresh: number }) {
  const { data, error } = useApi<Service[]>("/api/services", refresh);
  if (!data) return <Message error={error} />;
  if (!data.length) return <Message empty="No services yet. They appear here once service_create has been used." />;
  const service = data.find((s) => s.name === selected) ?? data[0];

  return (
    <div className="split documents">
      <div className="pane">
        <ul className="objects">
          {data.map((s) => (
            <li key={s.name}>
              <a href={`#services/${s.name}`} className={s === service ? "selected" : ""}>{s.name}</a>{" "}
              <span className="muted">{s.liveVersion ? `v${s.liveVersion}` : "not running"}</span>
              {s.problem && <span className="flag" title={s.problem}> !</span>}
            </li>
          ))}
        </ul>
      </div>
      <div className="pane detail">
        <Detail key={service.name} service={service} show={params.get("show")} refresh={refresh} />
      </div>
    </div>
  );
}

function Detail({ service, show, refresh }: { service: Service; show: string | null; refresh: number }) {
  const { name, liveVersion } = service;
  // Without a choice: what runs, or the draft if nothing does.
  const shown = show ?? (liveVersion ? String(liveVersion) : "draft");
  const path = `/api/services/${encodeURIComponent(name)}`;
  const { data, error } = useApi<ServiceDetail>(shown === "draft" ? path : `${path}?version=${Number(shown)}`, refresh);
  if (!data) return <Message error={error} />;

  const { "README.md": readme, ...java } = data.files;

  return (
    <>
      <h2>{name} <span className="muted">{liveVersion ? `version ${liveVersion} is running` : "not running"}</span></h2>
      {data.problem && <p className="error">Could not be started: {data.problem}</p>}
      <div className="filters">
        <label>
          Show{" "}
          <select value={shown} onChange={(e) => (location.hash = `services/${name}?show=${e.target.value}`)}>
            <option value="draft">Draft{service.draftDiffers ? " (not deployed)" : ""}</option>
            {[...data.versions].reverse().map((v) => (
              <option key={v.version} value={v.version}>
                v{v.version}{v.version === liveVersion ? " (running)" : ""} · {when(v.created_at)}
              </option>
            ))}
          </select>
        </label>
      </div>

      <h3>Documentation</h3>
      {readme ? <Markdown text={readme} /> : <p className="muted">No README.md in this {shown === "draft" ? "draft" : "version"}.</p>}

      <h3>Running now</h3>
      {data.apis.length || data.actions.length ? (
        <>
          <ul className="api">
            {data.apis.map((api) => <li key={api}><code>{api}</code></li>)}
          </ul>
          <p>Process actions: {data.actions.length ? data.actions.join(", ") : <span className="muted">none</span>}</p>
        </>
      ) : (
        <p className="muted">
          {liveVersion ? "It offers no APIs or process actions." : "Nothing. APIs and process actions are listed once it is deployed."}
        </p>
      )}

      <h3>Code ({Object.keys(java).length} files)</h3>
      {Object.entries(java).map(([file, content]) => (
        <details key={`${shown}/${file}`}>
          <summary>{file}</summary>
          <pre>{content}</pre>
        </details>
      ))}

      <h3>Versions ({data.versions.length})</h3>
      {data.versions.length ? (
        <table className="matrix">
          <thead><tr><th>Version</th><th>Deployed</th><th>Why</th></tr></thead>
          <tbody>
            {[...data.versions].reverse().map((v) => (
              <tr key={v.version}>
                <td>v{v.version}</td>
                <td>{when(v.created_at)}</td>
                <td className="text">{v.note}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <p className="muted">Never deployed.</p>
      )}
    </>
  );
}
