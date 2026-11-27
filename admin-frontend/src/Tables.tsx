import type { Named, Schema, Table } from "./api";
import { count, sentence } from "./Erd";
import { TableData } from "./TableData";

const KINDS: Record<string, string> = { view: "Views", function: "Functions", sequence: "Sequences", type: "Types" };

/** The address of a table's structure, or with view settings, of its rows. */
export const link = (name: string, rows?: Record<string, string>) =>
  `#datamodel/tables?${new URLSearchParams({ name, ...(rows && { show: "rows", ...rows }) })}`;

/** A column's definition, as the server writes it: type, "not null", then "identity" or "default ...". */
function parts(definition: string) {
  const [, type, required, identity, value] = /^([\s\S]*?)( not null)?(?:( identity)| default ([\s\S]*))?$/.exec(definition)!;
  return { type, required: !!required, value: identity ? "identity" : (value ?? "") };
}

/** Like a database tool: what there is on the left, the chosen one on the right. */
export function Tables({ schema, params, refresh }: { schema: Schema; params: URLSearchParams; refresh: number }) {
  const selected = params.get("name");
  const showRows = params.get("show") === "rows";
  const other = schema.others.find((o) => `${o.kind}:${o.name}` === selected);
  const table = other ? undefined : (schema.tables.find((t) => t.name === selected) ?? schema.tables[0]);

  return (
    <div className="split documents">
      <div className="pane">
        <h3>Tables ({schema.tables.length})</h3>
        <ul className="objects">
          {schema.tables.map((t) => (
            <li key={t.name}>
              <a href={link(t.name, showRows ? {} : undefined)} className={t === table ? "selected" : ""}>{t.name}</a>{" "}
              <span className="muted">{count(t.rows, "row")}</span>
            </li>
          ))}
        </ul>
        {Object.entries(KINDS).map(([kind, title]) => {
          const items = schema.others.filter((o) => o.kind === kind);
          return items.length ? (
            <div key={kind}>
              <h3>{title} ({items.length})</h3>
              <ul className="objects">
                {items.map((o) => (
                  <li key={o.name}>
                    <a href={link(`${kind}:${o.name}`)} className={o === other ? "selected" : ""}>{o.name}</a>
                  </li>
                ))}
              </ul>
            </div>
          ) : null;
        })}
      </div>
      <div className="pane detail">
        {table && (
          <>
            <h2>{table.name} <span className="muted">{count(table.rows, "row")}</span></h2>
            <nav className="views">
              <a href={link(table.name)} className={showRows ? "" : "selected"}>Structure</a>
              <a href={link(table.name, {})} className={showRows ? "selected" : ""}>Data</a>
            </nav>
            {showRows
              ? <TableData key={table.name} table={table.name} params={params} refresh={refresh} />
              : <Detail table={table} schema={schema} />}
          </>
        )}
        {other && (
          <>
            <h2>{other.name} <span className="muted">{other.kind}</span></h2>
            <pre>{other.definition || "Nothing more to show."}</pre>
          </>
        )}
      </div>
    </div>
  );
}

function Detail({ table, schema }: { table: Table; schema: Schema }) {
  const keys = (column: string) =>
    [
      table.primaryKey.includes(column) && "PK",
      ...schema.relations
        .filter((r) => r.from === table.name && r.fromColumns.includes(column))
        .map((r) => `FK → ${r.to}`),
    ]
      .filter(Boolean)
      .join(", ");
  const usedBy = schema.relations.filter((r) => r.to === table.name);

  return (
    <>
      <h3>Columns ({table.columns.length})</h3>
      <table className="matrix">
        <thead>
          <tr><th>Name</th><th>Type</th><th>Not null</th><th>Default</th><th>Key</th></tr>
        </thead>
        <tbody>
          {table.columns.map((column) => {
            const { type, required, value } = parts(column.definition);
            return (
              <tr key={column.name}>
                <td><b>{column.name}</b></td>
                <td>{type}</td>
                <td>{required ? "yes" : ""}</td>
                <td>{value}</td>
                <td>{keys(column.name)}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
      <Definitions title="Constraints" items={table.constraints} />
      <Definitions title="Indexes" items={table.indexes} />
      <Definitions title="Triggers" items={table.triggers} />
      <h3>Used by ({usedBy.length})</h3>
      {usedBy.length ? (
        <ul>
          {usedBy.map((r) => (
            <li key={`${r.from}.${r.name}`}><a href={link(r.from)}>{r.from}</a> <span className="muted">{sentence(r)}</span></li>
          ))}
        </ul>
      ) : (
        <p className="muted">No other table points at this one.</p>
      )}
    </>
  );
}

function Definitions({ title, items }: { title: string; items: Named[] }) {
  return (
    <>
      <h3>{title} ({items.length})</h3>
      {items.length ? (
        <table className="matrix">
          <tbody>
            {items.map((item) => (
              <tr key={item.name}>
                <td>{item.name}</td>
                <td className="text">{item.definition}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <p className="muted">None.</p>
      )}
    </>
  );
}
