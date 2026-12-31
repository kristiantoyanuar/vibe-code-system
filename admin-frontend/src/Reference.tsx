import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@carbon/react";
import { API, type Flow, type Schema, useApi } from "./api";
import { Markdown } from "./Markdown";
import { jump } from "./Specification";
import { Message } from "./ui";

type Made = { name: string; version: number; requirements: string[] };
type Reference = {
  services: (Made & { apis: string[]; actions: string[]; readme: string | null })[];
  processes: (Made & { note: string; flow?: Flow; problem?: string })[];
  screens: (Made & { title: string; kind: string; apis: string[] })[];
};

function Implements({ codes }: { codes: string[] }) {
  if (!codes.length) return <p className="doc__gap">No requirement is linked to it.</p>;
  return (
    <p>
      Implements {codes.map((code, i) => <span key={code}>{i > 0 && ", "}<a href={`#requirements/${code}`}>{code}</a></span>)}
    </p>
  );
}

const PARTS = ["Tables", "Services", "Processes", "Screens"];

/** What the application is made of, each part with the requirements it implements. */
export function TechnicalReference({ refresh }: { refresh: number }) {
  const schema = useApi<Schema>(`${API}/db/schema`, refresh);
  const reference = useApi<Reference>(`${API}/documentation/reference`, refresh);
  if (!schema.data || !reference.data) return <Message error={schema.error ?? reference.error} />;
  const { services, processes, screens } = reference.data;
  const names: Record<string, string[]> = {
    Tables: schema.data.tables.map((t) => t.name),
    Services: services.map((s) => s.name),
    Processes: processes.map((p) => p.name),
    Screens: screens.map((s) => s.name),
  };
  const id = (part: string, name = "") => `ref-${part}-${name}`;
  const none = <p className="muted">None yet.</p>;

  return (
    <div className="doc">
      <nav className="doc__contents" aria-label="Contents">
        {PARTS.map((part) => (
          <div key={part}>
            <a href={`#${id(part)}`} onClick={jump(id(part))}>{part}</a> <span className="muted">{names[part].length}</span>
            {names[part].map((name) => (
              <div key={name} style={{ paddingInlineStart: "1rem" }}>
                <a href={`#${id(part, name)}`} onClick={jump(id(part, name))}>{name}</a>
              </div>
            ))}
          </div>
        ))}
      </nav>
      <div className="doc__body">
        <section id={id("Tables")}>
          <h2>Tables</h2>
          {!schema.data.tables.length && none}
          {schema.data.tables.map((table) => (
            <article key={table.name} id={id("Tables", table.name)} className="doc__item">
              <h3><a href="#datamodel/tables">{table.name}</a></h3>
              <Table size="sm">
                <TableHead><TableRow><TableHeader>Column</TableHeader><TableHeader>Definition</TableHeader></TableRow></TableHead>
                <TableBody>
                  {table.columns.map((c) => (
                    <TableRow key={c.name}><TableCell>{c.name}</TableCell><TableCell>{c.definition}</TableCell></TableRow>
                  ))}
                </TableBody>
              </Table>
              {table.constraints.length > 0 && (
                <ul>{table.constraints.map((c) => <li key={c.name}><code>{c.definition}</code></li>)}</ul>
              )}
            </article>
          ))}
        </section>
        <section id={id("Services")}>
          <h2>Services</h2>
          {!services.length && none}
          {services.map((service) => (
            <article key={service.name} id={id("Services", service.name)} className="doc__item">
              <h3><a href={`#services/${service.name}`}>{service.name}</a> <span className="muted">v{service.version}</span></h3>
              <Implements codes={service.requirements} />
              {service.apis.length > 0 && <ul>{service.apis.map((api) => <li key={api}><code>{api}</code></li>)}</ul>}
              {service.actions.length > 0 && <p>Actions: {service.actions.join(", ")}</p>}
              {service.readme?.trim() ? <Markdown text={service.readme} /> : <p className="doc__gap">No README.md.</p>}
            </article>
          ))}
        </section>
        <section id={id("Processes")}>
          <h2>Processes</h2>
          {!processes.length && none}
          {processes.map((process) => (
            <article key={process.name} id={id("Processes", process.name)} className="doc__item">
              <h3><a href={`#processes/${process.name}`}>{process.name}</a> <span className="muted">v{process.version}</span></h3>
              <Implements codes={process.requirements} />
              {process.note && <p>{process.note}</p>}
              {process.problem && <p className="doc__gap">{process.problem}</p>}
              {process.flow && (
                <ul>
                  {process.flow.steps.map((step) => (
                    <li key={step.id}>{step.id} <span className="muted">{step.kind}{step.action && `: ${step.action}`}</span></li>
                  ))}
                </ul>
              )}
            </article>
          ))}
        </section>
        <section id={id("Screens")}>
          <h2>Screens</h2>
          {!screens.length && none}
          {screens.map((screen) => (
            <article key={screen.name} id={id("Screens", screen.name)} className="doc__item">
              <h3><a href={`#screens/${screen.name}`}>{screen.name}</a> <span className="muted">{screen.title} · {screen.kind} · v{screen.version}</span></h3>
              <Implements codes={screen.requirements} />
              {screen.apis.length > 0 && <ul>{screen.apis.map((api) => <li key={api}><code>{api}</code></li>)}</ul>}
            </article>
          ))}
        </section>
      </div>
    </div>
  );
}
