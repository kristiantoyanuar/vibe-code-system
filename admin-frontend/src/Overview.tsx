import { ContentSwitcher, Switch, Tile } from "@carbon/react";
import { API, type Item, type ProgressRow, type Release, type Service, useApi } from "./api";
import type { Coverage } from "./coverage";
import { documented, outOfDate, type Guide } from "./guideRules";
import { attention, groupRows, lifecycle, percent, STAGE_TEXT, STAGES_IN_ORDER, tally, type Stage, type Tally } from "./lifecycle";
import { useModules } from "./modules";
import { Message } from "./ui";

type Props = { params: URLSearchParams; refresh: number };

/** A bar for the share of requirements that have reached a stage. */
function Share({ part, whole, stage }: { part: number; whole: number; stage: Stage }) {
  return (
    <span className={`share ${stage}`} title={`${part} of ${whole}`}>
      <span className="share__bar"><span style={{ inlineSize: `${percent(part, whole)}%` }} /></span>
      <span className="share__text">{part}/{whole}</span>
    </span>
  );
}

function Pipeline({ counts }: { counts: Tally }) {
  return (
    <div className="pipeline">
      {STAGES_IN_ORDER.map((stage, n) => (
        <div key={stage} className="pipeline__step">
          <Tile className={`stat pipeline__tile ${stage}`}>
            <a href={`#requirements?lens=${stage}`}>
              <div className="label">{STAGE_TEXT[stage].title}</div>
              <div className="value">{counts[stage]} <span className="pct">{percent(counts[stage], counts.total)} %</span></div>
              <div className="note">{STAGE_TEXT[stage].note}</div>
              <Share part={counts[stage]} whole={counts.total} stage={stage} />
            </a>
          </Tile>
          {n < STAGES_IN_ORDER.length - 1 && <span className="pipeline__arrow" aria-hidden="true">→</span>}
        </div>
      ))}
    </div>
  );
}

/** The helicopter view: how far the requirements are on the way from defined to live, and what needs a look. */
export function Overview({ params, refresh }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>(`${API}/releases`, refresh);
  const items = useApi<Item[]>(`${API}/requirements`, refresh);
  const progress = useApi<ProgressRow[]>(`${API}/implementations`, refresh);
  const coverage = useApi<Coverage>(`${API}/test-coverage`, refresh);
  const services = useApi<Service[]>(`${API}/services`, refresh);
  const guide = useApi<Guide>(`${API}/docs`, refresh);

  const error = modules.error ?? releases.error ?? items.error ?? progress.error ?? coverage.error ?? services.error ?? guide.error;
  if (!modules.data || !releases.data || !items.data || !progress.data || !coverage.data || !services.data || !guide.data) {
    return <Message error={error} />;
  }

  const by = params.get("group") === "release" ? "release" : "module";
  const set = (group: string) => {
    history.replaceState(null, "", `#overview${group === "module" ? "" : `?group=${group}`}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };

  const rows = lifecycle(items.data, progress.data, coverage.data);
  const groups = groupRows(rows, by, modules.data, releases.data);
  const todo = attention(rows, services.data, outOfDate(guide.data).map((p) => p.code));
  // Only functions are documented: a rule or a quality is explained on the page of the function it belongs to.
  const written = documented(guide.data);
  const draft = rows.length - rows.filter((r) => r.defined).length;

  if (!rows.length) return <Message empty="No requirements yet. Functional requirements, business rules and non-functional requirements show here once they exist." />;

  return (
    <>
      <Pipeline counts={tally(rows)} />
      <div className="toolbar">
        <span className="muted">
          Of {rows.length} requirements{draft > 0 && ` (${draft} still draft)`}. Every number links to the requirements behind it.
        </span>
        <span className="grow">
          <ContentSwitcher size="sm" aria-label="Group by" selectedIndex={by === "module" ? 0 : 1} onChange={({ name }) => set(String(name))}>
            <Switch name="module" text="By module" />
            <Switch name="release" text="By release" />
          </ContentSwitcher>
        </span>
      </div>
      <table className="overview">
        <thead>
          <tr>
            <th>{by === "module" ? "Module" : "Release"}</th>
            {STAGES_IN_ORDER.map((stage) => <th key={stage}>{STAGE_TEXT[stage].title}</th>)}
            <th>Documented</th>
          </tr>
        </thead>
        <tbody>
          {groups.map((group) => {
            const counts = tally(group.rows);
            const functions = group.rows.filter((r) => r.item.type === "functional_requirement");
            return (
              <tr key={group.key}>
                <th scope="row" style={{ paddingInlineStart: `${0.5 + group.depth * 1.25}rem` }}>
                  <a href={group.href()}>{group.name}</a> <span className="muted">{counts.total}</span>
                </th>
                {STAGES_IN_ORDER.map((stage) => (
                  <td key={stage}>
                    <a href={group.href(stage)}><Share part={counts[stage]} whole={counts.total} stage={stage} /></a>
                  </td>
                ))}
                <td>
                  <a href="#guide"><Share part={functions.filter((r) => written.has(r.item.code)).length} whole={functions.length} stage="live" /></a>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>

      <h2>Needs attention</h2>
      {todo.length === 0 ? (
        <p className="muted">Nothing: no failing tests, nothing out of date, nothing waiting to be deployed.</p>
      ) : (
        <ul className="attention">
          {todo.map((a) => (
            <li key={a.key}>
              <a href={a.href}>
                <span className={`mark ${a.key === "failing" || a.key === "problem" ? "failed" : "stale"}`}>{a.mark}</span>
                <b>{a.count}</b> {a.label}
                <span className="muted"> {a.examples.join(", ")}{a.count > a.examples.length ? ", …" : ""}</span>
              </a>
            </li>
          ))}
        </ul>
      )}
    </>
  );
}
