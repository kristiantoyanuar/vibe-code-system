import { Tag } from "@carbon/react";
import { API, type Flow, type ProcessFlow, type Route, useApi } from "./api";
import { type Box, boxText, draw } from "./flow";
import { Message, Warning } from "./ui";

const KIND = { start: "start", wait: "waits for a person", action: "the application does this", fork: "decision", join: "", end: "end" };

function Shape({ box }: { box: Box }) {
  const { step, x, y, width, height } = box;
  const left = x - width / 2;
  const round = step.kind === "start" || step.kind === "end";
  const shape =
    step.kind === "fork" ? (
      <polygon points={`${left},${y + height / 2} ${left + 14},${y} ${left + width - 14},${y} ${left + width},${y + height / 2} ${left + width - 14},${y + height} ${left + 14},${y + height}`} />
    ) : (
      <rect x={left} y={y} width={width} height={height} rx={round ? height / 2 : 6} />
    );
  const doer = step.kind === "wait" ? "a person" : step.kind === "action" ? "the application" : "";
  const first = y + height / 2 + 5 - ((box.lines.length - 1 + (doer ? 1 : 0)) * 17) / 2;
  return (
    <g className={`step ${step.kind}`}>
      <title>{`${KIND[step.kind]}: ${box.lines.join(" ")} (id ${step.id})`}</title>
      {shape}
      {box.lines.map((line, i) => <text key={i} x={x} y={first + i * 17}>{line}</text>)}
      {doer && <text x={x} y={first + box.lines.length * 17} className="sub">{doer}</text>}
    </g>
  );
}

function Diagram({ flow }: { flow: Flow }) {
  const drawing = draw(flow);
  return (
    <div className="diagram">
      <svg width={drawing.width} height={drawing.height} role="img" aria-label="Process diagram. The routes below say the same in words.">
        <defs>
          <marker id="arrow" viewBox="0 0 8 8" refX="8" refY="4" markerWidth="8" markerHeight="8" orient="auto">
            <path d="M0 0 L8 4 L0 8 z" fill="currentColor" />
          </marker>
        </defs>
        {drawing.arrows.map((arrow) => {
          const [[x1, y1], [x2, y2]] = arrow.points;
          // A loop leaves from the side, so its answer goes above the line.
          const side = y1 === y2;
          return (
            <g key={arrow.key}>
              <polyline points={arrow.points.map((p) => p.join(",")).join(" ")} markerEnd="url(#arrow)" />
              {arrow.label && (
                <text className="answer" x={side ? x1 + 18 : x1 + (x2 - x1) * 0.3} y={side ? y1 - 6 : y1 + (y2 - y1) * 0.3 + 4}>{arrow.label}</text>
              )}
            </g>
          );
        })}
        {drawing.boxes.map((box) => <Shape key={box.step.id} box={box} />)}
      </svg>
    </div>
  );
}

/** One way through, as a row of what happens: steps, and the answer taken at each decision. */
function Way({ flow, route }: { flow: Flow; route: Route }) {
  const step = (id: string) => flow.steps.find((s) => s.id === id)!;
  const parts = route.lines.flatMap((id) => {
    const line = flow.lines.find((l) => l.id === id)!;
    const from = step(line.from);
    const to = step(line.to);
    return [
      from.kind === "fork" && <span className="muted">{boxText(flow, from)} <b>{line.otherwise ? "no" : "yes"}</b></span>,
      (to.kind === "wait" || to.kind === "action") && <Tag as="span" size="sm" type={to.kind === "wait" ? "blue" : "green"}>{boxText(flow, to)}</Tag>,
    ].filter(Boolean);
  });
  // A join is not drawn, so name the step it leads to.
  let back = route.backTo ? step(route.backTo) : null;
  while (back?.kind === "join") back = step(flow.lines.find((l) => l.from === back!.id)!.to);
  return (
    <li>
      {parts.map((part, i) => <span key={i}>{i > 0 && " → "}{part}</span>)}
      {" → "}
      <span className="muted">{back ? `goes back to ${boxText(flow, back)}` : "end"}</span>
    </li>
  );
}

export function FlowView({ name, version, refresh }: { name: string; version: number; refresh: number }) {
  const { data, error } = useApi<ProcessFlow>(`${API}/definitions/bpmn/${encodeURIComponent(name)}/flow?version=${version}`, refresh);
  if (!data) return <Message error={error} />;
  if (!data.flow) return <Warning title="This version cannot be shown or run:" text={data.problem} />;

  return (
    <>
      <p className="muted">Drawn from what the application reads and runs, not from any layout in the saved file.</p>
      <Diagram flow={data.flow} />
      <h3>Every route ({data.flow.routes.length}{data.flow.moreRoutes && " shown, there are more"})</h3>
      <ol className="routes">
        {data.flow.routes.map((route) => <Way key={route.lines.join()} flow={data.flow!} route={route} />)}
      </ol>
    </>
  );
}
