import { useState } from "react";
import { type Relation, type Schema, type Table, useApi } from "./api";
import { HEAD, type Line, type Placed, ROW, draw, type } from "./erd";
import { Message } from "./ui";

const count = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

const inRelation = (relation: Relation, table: string) => relation.from === table || relation.to === table;

function Box({ box, relations, pick }: { box: Placed; relations: Relation[]; pick: (name: string | null) => void }) {
  const { table, x, y, width, height } = box;
  return (
    <g className="entity" onMouseEnter={() => pick(table.name)} onMouseLeave={() => pick(null)}>
      <rect x={x} y={y} width={width} height={height} rx={6} />
      <line x1={x} x2={x + width} y1={y + HEAD} y2={y + HEAD} />
      <text className="title" x={x + 8} y={y + 19}>{table.name}</text>
      <text className="sub end" x={x + width - 8} y={y + 19}>{count(table.rows, "row")}</text>
      {table.columns.map((column, i) => {
        const key = table.primaryKey.includes(column.name);
        const foreign = relations.some((r) => r.from === table.name && r.fromColumns.includes(column.name));
        const required = column.definition.includes(" not null");
        const at = y + HEAD + i * ROW + 15;
        return (
          <g key={column.name}>
            <title>{`${column.name}: ${column.definition}`}</title>
            <text className="mark" x={x + 8} y={at}>{[key && "PK", foreign && "FK"].filter(Boolean).join(" ")}</text>
            <text className={required ? "required" : ""} x={x + 46} y={at}>{column.name}</text>
            <text className="sub end" x={x + width - 8} y={at}>{type(column.definition)}</text>
          </g>
        );
      })}
    </g>
  );
}

/** The ends of a line: three prongs where many rows may point, a bar where one, and a circle if it may be empty. */
function Ends({ line }: { line: Line }) {
  const [x1, y1] = line.points[0];
  const [x2, y2] = line.points[line.points.length - 1];
  // Which way each end leaves its table.
  const a = Math.sign(line.points[1][0] - x1);
  const b = Math.sign(line.points[line.points.length - 2][0] - x2);
  return (
    <>
      {line.relation.single ? (
        <path d={`M${x1 + a * 7} ${y1 - 6} v12`} />
      ) : (
        <path d={`M${x1} ${y1 - 6} L${x1 + a * 11} ${y1} L${x1} ${y1 + 6}`} />
      )}
      <path d={`M${x2 + b * 7} ${y2 - 6} v12`} />
      {line.relation.optional && <circle cx={x2 + b * 15} cy={y2} r={4} />}
    </>
  );
}

function Diagram({ schema, picked, pick }: { schema: Schema; picked: string | null; pick: (name: string | null) => void }) {
  const drawing = draw(schema.tables, schema.relations);
  // The picked table's lines are drawn last, on top.
  const lines = [...drawing.lines].sort(
    (a, b) => Number(!!picked && inRelation(a.relation, picked)) - Number(!!picked && inRelation(b.relation, picked)),
  );
  return (
    <div className="diagram erd">
      <svg width={drawing.width} height={drawing.height} role="img" aria-label="Tables and their relationships. The list below says the same in words.">
        {lines.map((line) => (
          <g
            key={`${line.relation.from}.${line.relation.name}`}
            className={`relation ${picked ? (inRelation(line.relation, picked) ? "on" : "off") : ""}`}
          >
            <title>{sentence(line.relation)}</title>
            <polyline points={line.points.map((p) => p.join(",")).join(" ")} />
            <Ends line={line} />
          </g>
        ))}
        {drawing.boxes.map((box) => <Box key={box.table.name} box={box} relations={schema.relations} pick={pick} />)}
      </svg>
    </div>
  );
}

function sentence(r: Relation) {
  const each = `each ${r.from} row ${r.optional ? "may point" : "points"} to one ${r.to} row`;
  const shared = r.single ? "no two to the same one" : "many can point to the same one";
  return `${r.from}.${r.fromColumns.join(", ")} → ${r.to}: ${each}; ${shared}`;
}

/** Everything the database enforces on one table, as PostgreSQL writes it. */
function Rules({ table }: { table: Table }) {
  const parts = [...table.constraints, ...table.indexes, ...table.triggers];
  return (
    <details>
      <summary>
        {table.name} <span className="muted">{count(table.columns.length, "column")}, {count(parts.length, "rule or index", "rules and indexes")}</span>
      </summary>
      <table className="matrix">
        <tbody>
          {[...table.columns, ...parts].map((part, i) => (
            <tr key={i}>
              <td>{i < table.columns.length ? part.name : <span className="muted">{part.name}</span>}</td>
              <td>{part.definition}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </details>
  );
}

export function Erd({ refresh }: { refresh: number }) {
  const [picked, setPicked] = useState<string | null>(null);
  const { data, error } = useApi<Schema>("/api/db/schema", refresh);
  if (!data) return <Message error={error} />;
  if (!data.tables.length) {
    return <Message empty="The application has no tables yet. They appear here once a migration has been applied." />;
  }

  return (
    <>
      <p className="muted">
        Drawn from the tables that really exist, not from the data model text. A three-pronged end means many, a bar
        means one, a circle means it may be empty. Bold columns are required. Point at a table to see its lines.
      </p>
      <Diagram schema={data} picked={picked} pick={setPicked} />
      <h3>Relationships ({data.relations.length})</h3>
      {data.relations.length ? (
        <ul>
          {data.relations.map((r) => <li key={`${r.from}.${r.name}`}>{sentence(r)}</li>)}
        </ul>
      ) : (
        <p className="muted">No foreign keys: no table points at another.</p>
      )}
      <h3>Tables ({data.tables.length})</h3>
      {data.tables.map((table) => <Rules key={table.name} table={table} />)}
    </>
  );
}
