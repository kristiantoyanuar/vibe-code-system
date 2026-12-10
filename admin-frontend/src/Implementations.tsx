import { Tag } from "@carbon/react";
import { API, type ImplementationLink, type RequirementProgress, useApi } from "./api";
import { Message, Status, when } from "./ui";

const place = (link: ImplementationLink) =>
  link.kind === "service"
    ? `#services/${link.name}?show=${link.version}`
    : link.kind === "process"
      ? `#processes/${link.name}`
      : "#datamodel/migrations";

const label = (link: ImplementationLink) =>
  link.kind === "migration" ? `migration ${link.version} ${link.name}` : `${link.kind} ${link.name} v${link.version}`;

export function Progress({ value }: { value: string }) {
  return <Status value={value} />;
}

/** On a requirement's page: how far it is and everything built for it. */
export function ImplementedBy({ code, refresh }: { code: string; refresh: number }) {
  const { data, error } = useApi<RequirementProgress>(`${API}/implementations?code=${encodeURIComponent(code)}`, refresh);
  if (!data) return error === "HTTP 404" ? null : <Message error={error} />;

  const current = data.links.filter((link) => link.current);
  const earlier = data.links.filter((link) => !link.current);
  const row = (link: ImplementationLink) => (
    <li key={`${link.kind} ${link.name} ${link.version}`}>
      <a href={place(link)}>{label(link)}</a>{" "}
      {link.outdated && <span className="flag" title="The requirement changed after this was linked"> ⚠ outdated</span>}
      <div className="muted">{when(link.created_at)} · {link.note}</div>
    </li>
  );

  return (
    <section>
      <h3>Implemented by <Progress value={data.progress} /></h3>
      {data.completion && <p>Marked complete {when(data.completion.created_at)}: {data.completion.note}</p>}
      {current.length ? <ul>{current.map(row)}</ul> : <p className="muted">Nothing in use is linked.</p>}
      {earlier.length > 0 && (
        <details>
          <summary>Earlier versions ({earlier.length})</summary>
          <ul>{earlier.map(row)}</ul>
        </details>
      )}
    </section>
  );
}

/** On an artifact's page: the requirements one version of it was linked to. */
export function Implements({ kind, name, version, refresh }: { kind: string; name: string; version: number; refresh: number }) {
  const query = new URLSearchParams({ kind, name, version: String(version) });
  const { data, error } = useApi<ImplementationLink[]>(`${API}/implementations?${query}`, refresh);
  if (!data) return <Message error={error} />;
  return <Codes links={data} />;
}

export function Codes({ links }: { links: ImplementationLink[] }) {
  if (!links.length) return <p className="muted">Implements: no requirement is linked.</p>;
  return (
    <p className="codes">
      Implements:{" "}
      {links.map((link) => (
        <Tag as="a" key={link.code} size="sm" type="blue" href={`#requirements/${link.code}`} title={link.title}>
          {link.code}{link.outdated ? " ⚠" : ""}
        </Tag>
      ))}
    </p>
  );
}
