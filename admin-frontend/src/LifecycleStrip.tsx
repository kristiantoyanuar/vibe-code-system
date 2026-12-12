import { Tag } from "@carbon/react";
import { API, type Item, type RequirementProgress, type Service, useApi } from "./api";
import { buildCoverage, LABELS, type Coverage, type Node } from "./coverage";
import { label, place } from "./Implementations";
import { BUILT_TYPES } from "./lifecycle";

const TEST_TAG = { passed: "green", failed: "red", stale: "warm-gray", notrun: "gray", uncovered: "cool-gray", nocriteria: "purple" } as const;

function find(nodes: Node[], code: string): Node | undefined {
  for (const node of nodes) {
    if (node.kind === "requirement" && node.code === code) return node;
    const below = find(node.children, code);
    if (below) return below;
  }
}

/** One step of the way: its state in a word, then what stands behind it. */
function Step({ title, state, kind, children }: { title: string; state: string; kind: string; children?: React.ReactNode }) {
  return (
    <div className={`step ${kind}`}>
      <div className="step__title">{title}</div>
      <div className="step__state">{state}</div>
      <div className="step__what">{children}</div>
    </div>
  );
}

/** On a built requirement's page: defined, built, tested, live, each with what stands behind it. */
export function LifecycleStrip({ item, refresh }: { item: Item; refresh: number }) {
  const progress = useApi<RequirementProgress>(BUILT_TYPES.includes(item.type) ? `${API}/implementations?code=${encodeURIComponent(item.code)}` : null, refresh);
  const coverage = useApi<Coverage>(BUILT_TYPES.includes(item.type) ? `${API}/test-coverage` : null, refresh);
  const services = useApi<Service[]>(BUILT_TYPES.includes(item.type) ? `${API}/services` : null, refresh);
  const found = services.data;
  if (!BUILT_TYPES.includes(item.type) || !progress.data || !coverage.data || !found) return null;

  const node = find(buildCoverage(coverage.data), item.code);
  const current = progress.data.links.filter((link) => link.current);
  const drafts = current.filter((link) => link.kind === "service" && found.find((s) => s.name === link.name)?.draftDiffers);
  const stage = progress.data.progress;
  const counts = node?.counts;
  const criteria = counts ? counts.passed + counts.failed + counts.stale + counts.notrun + counts.uncovered : 0;
  const test = node?.status ?? "uncovered";

  const defined = item.status === "agreed";
  const built = stage !== "not started";
  const live = stage === "complete";

  return (
    <div className="lifecycle" aria-label="Where this requirement stands">
      <Step title="Defined" kind={defined ? "done" : "todo"} state={defined ? "✓ agreed" : "· draft"}>
        version {item.version}, {criteria} {criteria === 1 ? "criterion" : "criteria"}
      </Step>
      <span className="step__arrow" aria-hidden="true">→</span>
      <Step title="Built" kind={built ? (stage === "outdated" ? "warn" : "done") : "todo"} state={built ? (stage === "outdated" ? "⚠ changed since" : "✓ " + stage) : "· not started"}>
        {current.length === 0 ? "nothing in use is linked" : current.slice(0, 3).map((link) => (
          <div key={`${link.kind} ${link.name} ${link.version}`}><a href={place(link)}>{label(link)}</a></div>
        ))}
        {current.length > 3 && <div className="muted">+{current.length - 3} more below</div>}
      </Step>
      <span className="step__arrow" aria-hidden="true">→</span>
      <Step title="Tested" kind={test === "passed" ? "done" : test === "failed" ? "bad" : test === "stale" ? "warn" : "todo"} state={LABELS[test]}>
        {criteria ? `${counts!.passed} of ${criteria} criteria pass` : "no criteria to test"}
        <div><a href={`#quality/${item.code}`}>open the tests</a></div>
        {node && node.status !== "passed" && <Tag as="span" size="sm" type={TEST_TAG[test]}>{LABELS[test]}</Tag>}
      </Step>
      <span className="step__arrow" aria-hidden="true">→</span>
      <Step title="Live" kind={live ? (drafts.length ? "warn" : "done") : "todo"} state={live ? (drafts.length ? "◔ a newer draft waits" : "✓ in use") : "· not yet"}>
        {live
          ? drafts.length ? `${drafts.map((d) => d.name).join(", ")} has a draft that is not deployed` : "marked complete, what implements it is in use"
          : "complete is decided by you, after the tests"}
      </Step>
    </div>
  );
}
