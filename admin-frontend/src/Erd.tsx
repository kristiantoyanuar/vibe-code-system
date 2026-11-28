import { Add, Subtract } from "@carbon/icons-react";
import { Button, Checkbox } from "@carbon/react";
import { type PointerEvent, type RefObject, useEffect, useRef, useState } from "react";
import { type Relation, type Schema } from "./api";
import { HEAD, type Line, type Placed, ROW, draw, type } from "./erdLayout";

const ZOOM = { min: 0.25, max: 2, step: 1.25 };
const clamp = (zoom: number) => Math.min(ZOOM.max, Math.max(ZOOM.min, zoom));

export const count = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

const inRelation = (relation: Relation, table: string) => relation.from === table || relation.to === table;

type BoxProps = { box: Placed; relations: Relation[]; columns: boolean; pick: (name: string | null) => void };

function Box({ box, relations, columns, pick }: BoxProps) {
  const { table, x, y, width, height } = box;
  return (
    <g className="entity" onMouseEnter={() => pick(table.name)} onMouseLeave={() => pick(null)}>
      <rect x={x} y={y} width={width} height={height} rx={6} />
      {columns && <line x1={x} x2={x + width} y1={y + HEAD} y2={y + HEAD} />}
      <text className="title" x={x + 8} y={y + 19}>{table.name}</text>
      <text className="sub end" x={x + width - 8} y={y + 19}>{count(table.rows, "row")}</text>
      {columns && table.columns.map((column, i) => {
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

type DiagramProps = {
  schema: Schema;
  drawing: ReturnType<typeof draw>;
  columns: boolean;
  zoom: number;
  picked: string | null;
  pick: (name: string | null) => void;
};

function Diagram({ schema, drawing, columns, zoom, picked, pick }: DiagramProps) {
  // The picked table's lines are drawn last, on top.
  const lines = [...drawing.lines].sort(
    (a, b) => Number(!!picked && inRelation(a.relation, picked)) - Number(!!picked && inRelation(b.relation, picked)),
  );
  return (
      <svg width={drawing.width * zoom} height={drawing.height * zoom}
        viewBox={`0 0 ${drawing.width} ${drawing.height}`} role="img" aria-label="Tables and their relationships. The list below says the same in words.">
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
        {drawing.boxes.map((box) => (
          <Box key={box.table.name} box={box} relations={schema.relations} columns={columns} pick={pick} />
        ))}
      </svg>
  );
}

export function sentence(r: Relation) {
  const each = `each ${r.from} row ${r.optional ? "may point" : "points"} to one ${r.to} row`;
  const shared = r.single ? "no two to the same one" : "many can point to the same one";
  return `${r.from}.${r.fromColumns.join(", ")} → ${r.to}: ${each}; ${shared}`;
}

/** Dragging the drawing moves it in its frame, as a map. Touch screens already do this by themselves. */
function useDragToPan(frame: RefObject<HTMLDivElement | null>) {
  // Where the drag began: the pointer, and how far the frame was scrolled.
  const from = useRef<{ x: number; y: number; left: number; top: number }>(null);
  const [dragging, setDragging] = useState(false);
  // Only a drawing larger than its frame can be moved.
  const [movable, setMovable] = useState(false);

  // After every render, because zoom and columns change the drawing's size; and when the window changes.
  useEffect(() => {
    const measure = () => {
      const box = frame.current!;
      setMovable(box.scrollWidth > box.clientWidth || box.scrollHeight > box.clientHeight);
    };
    measure();
    addEventListener("resize", measure);
    return () => removeEventListener("resize", measure);
  });

  const stop = () => {
    from.current = null;
    setDragging(false);
  };

  return {
    className: `diagram erd${movable ? " movable" : ""}${dragging ? " dragging" : ""}`,
    onPointerDown: (event: PointerEvent) => {
      const box = frame.current!;
      const { left, top } = box.getBoundingClientRect();
      // The left button only, and not on a scrollbar.
      const onScrollbar = event.clientX - left > box.clientWidth || event.clientY - top > box.clientHeight;
      if (!movable || event.pointerType !== "mouse" || event.button !== 0 || onScrollbar) return;
      event.preventDefault(); // no text selection while dragging
      box.setPointerCapture(event.pointerId); // keep following outside the frame
      from.current = { x: event.clientX, y: event.clientY, left: box.scrollLeft, top: box.scrollTop };
      setDragging(true);
    },
    onPointerMove: (event: PointerEvent) => {
      const start = from.current;
      if (!start) return;
      frame.current!.scrollLeft = start.left - (event.clientX - start.x);
      frame.current!.scrollTop = start.top - (event.clientY - start.y);
    },
    onPointerUp: stop,
    onPointerCancel: stop,
    onLostPointerCapture: stop,
  };
}

export function Erd({ schema, columns }: { schema: Schema; columns: boolean }) {
  const [picked, setPicked] = useState<string | null>(null);
  const [zoom, setZoom] = useState(1);
  const frame = useRef<HTMLDivElement>(null);
  const drawing = draw(schema.tables, schema.relations, columns);
  const pan = useDragToPan(frame);

  /** The whole drawing in view, never larger than its own size. */
  const fit = () => {
    const box = frame.current!;
    const tallest = parseFloat(getComputedStyle(box).maxHeight);
    setZoom(clamp(Math.min(1, box.clientWidth / drawing.width, tallest / drawing.height)));
  };

  return (
    <>
      <div className="filters">
        <Checkbox id="show-columns" labelText="Show columns" checked={columns}
          onChange={(_, { checked }) => {
            // The setting is kept in the address, like the other views' settings.
            history.replaceState(null, "", `#datamodel/diagram${checked ? "?columns=true" : ""}`);
            dispatchEvent(new HashChangeEvent("hashchange"));
          }} />
        <div className="zoom">
          <Button kind="ghost" size="sm" hasIconOnly renderIcon={Subtract} iconDescription="Zoom out"
            onClick={() => setZoom(clamp(zoom / ZOOM.step))} disabled={zoom <= ZOOM.min} />
          <Button kind="ghost" size="sm" onClick={() => setZoom(1)} title="Actual size">{Math.round(zoom * 100)}%</Button>
          <Button kind="ghost" size="sm" hasIconOnly renderIcon={Add} iconDescription="Zoom in"
            onClick={() => setZoom(clamp(zoom * ZOOM.step))} disabled={zoom >= ZOOM.max} />
          <Button kind="tertiary" size="sm" onClick={fit}>Fit</Button>
        </div>
      </div>
      <p className="muted">
        Drawn from the tables that really exist, not from a written design. A three-pronged end means many, a bar
        means one, a circle means it may be empty.{columns && " Bold columns are required."} Point at a table to see its
        lines. Drag the drawing to move around it.
      </p>
      <div ref={frame} {...pan}>
        <Diagram schema={schema} drawing={drawing} columns={columns} zoom={zoom} picked={picked} pick={setPicked} />
      </div>
      <h3>Relationships ({schema.relations.length})</h3>
      {schema.relations.length ? (
        <ul>
          {schema.relations.map((r) => <li key={`${r.from}.${r.name}`}>{sentence(r)}</li>)}
        </ul>
      ) : (
        <p className="muted">No foreign keys: no table points at another.</p>
      )}
    </>
  );
}
