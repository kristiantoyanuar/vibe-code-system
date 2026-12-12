import { InlineNotification, Select, SelectItem, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@carbon/react";
import { API, type Service, type ServiceDetail, useApi } from "./api";
import { Code } from "./Code";
import { closeDetail, Drawer } from "./Drawer";
import { Implements } from "./Implementations";
import { Markdown } from "./Markdown";
import { Message, when } from "./ui";

/** The address of a service's page: which version is shown, and which file is open beside it. */
const link = (name: string, show: string | null, file: string | null) => {
  const query = new URLSearchParams();
  if (show) query.set("show", show);
  if (file) query.set("file", file);
  return `#services/${name}${query.size ? `?${query}` : ""}`;
};

/** The services: what each is for, what it offers and its code, for the running version or the draft. */
export function Services({ selected, params, refresh }: { selected?: string; params: URLSearchParams; refresh: number }) {
  const { data, error } = useApi<Service[]>(`${API}/services`, refresh);
  if (!data) return <Message error={error} />;
  if (!data.length) return <Message empty="No services yet. They appear here once service_create has been used." />;
  const service = data.find((s) => s.name === selected);
  const file = params.get("file");

  return (
    <div className="split documents services single">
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
      <Drawer open={!!service} wide={!!file} onClose={() => closeDetail(["file", "show"])} label="Service">
        {service && <Detail key={service.name} service={service} show={params.get("show")} file={file} refresh={refresh} />}
      </Drawer>
    </div>
  );
}

type DetailProps = { service: Service; show: string | null; file: string | null; refresh: number };

/** The service's page and, when a file is chosen, its code in a panel of its own. */
function Detail({ service, show, file, refresh }: DetailProps) {
  const { name, liveVersion } = service;
  // Without a choice: what runs, or the draft if nothing does.
  const shown = show ?? (liveVersion ? String(liveVersion) : "draft");
  const path = `${API}/services/${encodeURIComponent(name)}`;
  const { data, error } = useApi<ServiceDetail>(shown === "draft" ? path : `${path}?version=${Number(shown)}`, refresh);
  if (!data) return <Message error={error} />;

  const { "README.md": readme, ...java } = data.files;

  return (
    <div className={file ? "drawer__cols" : undefined}>
    <div>
      <h2>{name} <span className="muted">{liveVersion ? `version ${liveVersion} is running` : "not running"}</span></h2>
      {data.problem && <InlineNotification kind="error" lowContrast hideCloseButton title="Could not be started:" subtitle={data.problem} />}
      <div className="filters">
        <Select id="version" size="sm" inline labelText="Show" value={shown}
          onChange={(e) => (location.hash = link(name, e.target.value, file))}>
          <SelectItem value="draft" text={`Draft${service.draftDiffers ? " (not deployed)" : ""}`} />
          {[...data.versions].reverse().map((v) => (
            <SelectItem key={v.version} value={String(v.version)}
              text={`v${v.version}${v.version === liveVersion ? " (running)" : ""} · ${when(v.created_at)}`} />
          ))}
        </Select>
      </div>

      {shown !== "draft" && <Implements kind="service" name={name} version={Number(shown)} refresh={refresh} />}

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
      <ul className="objects">
        {Object.keys(java).map((path) => (
          <li key={path}>
            <a href={link(name, show, path)} className={path === file ? "selected" : ""}>{path}</a>
          </li>
        ))}
      </ul>

      <h3>Versions ({data.versions.length})</h3>
      {data.versions.length ? (
        <Table size="sm">
          <TableHead><TableRow><TableHeader>Version</TableHeader><TableHeader>Deployed</TableHeader><TableHeader>Why</TableHeader></TableRow></TableHead>
          <TableBody>
            {[...data.versions].reverse().map((v) => (
              <TableRow key={v.version}>
                <TableCell>v{v.version}</TableCell>
                <TableCell>{when(v.created_at)}</TableCell>
                <TableCell className="text">{v.note}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      ) : (
        <p className="muted">Never deployed.</p>
      )}
    </div>
    {file && (
      <div className="code-pane">
        <div className="filters">
          <h2>{file}</h2>
          <a href={link(name, show, null)} className="close">Close file</a>
        </div>
        {java[file] !== undefined ? (
          <Code key={`${shown}/${file}`} code={java[file]} />
        ) : (
          <p className="muted">There is no {file} in this {shown === "draft" ? "draft" : "version"}.</p>
        )}
      </div>
    )}
    </div>
  );
}
