import { ContentSwitcher, Switch, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@carbon/react";
import type { Named, Schema, Table as DbTable } from "./api";
import { closeDetail, Drawer } from "./Drawer";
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
  const table = other ? undefined : schema.tables.find((t) => t.name === selected);

  return (
    <div className="split documents single">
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
      <Drawer open={!!(table || other)} onClose={() => closeDetail(["name", "show", "sort", "desc", "offset", "search"], true)} label="Table">
        {table && (
          <>
            <h2>{table.name} <span className="muted">{count(table.rows, "row")}</span></h2>
            <div className="views">
              <ContentSwitcher size="sm" aria-label="Show" selectedIndex={showRows ? 1 : 0}
                onChange={({ name }) => (location.hash = link(table.name, name === "data" ? {} : undefined))}>
                <Switch name="structure" text="Structure" />
                <Switch name="data" text="Data" />
              </ContentSwitcher>
            </div>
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
      </Drawer>
    </div>
  );
}

function Detail({ table, schema }: { table: DbTable; schema: Schema }) {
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
      <Table size="sm">
        <TableHead>
          <TableRow><TableHeader>Name</TableHeader><TableHeader>Type</TableHeader><TableHeader>Not null</TableHeader><TableHeader>Default</TableHeader><TableHeader>Key</TableHeader></TableRow>
        </TableHead>
        <TableBody>
          {table.columns.map((column) => {
            const { type, required, value } = parts(column.definition);
            return (
              <TableRow key={column.name}>
                <TableCell><b>{column.name}</b></TableCell>
                <TableCell>{type}</TableCell>
                <TableCell>{required ? "yes" : ""}</TableCell>
                <TableCell>{value}</TableCell>
                <TableCell>{keys(column.name)}</TableCell>
              </TableRow>
            );
          })}
        </TableBody>
      </Table>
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
        <Table size="sm">
          <TableBody>
            {items.map((item) => (
              <TableRow key={item.name}>
                <TableCell>{item.name}</TableCell>
                <TableCell className="text">{item.definition}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      ) : (
        <p className="muted">None.</p>
      )}
    </>
  );
}
