import { Table, TableBody, TableCell, TableRow, Tag, Tile } from "@carbon/react";
import { API, type Change, type Item, type Link, type ProgressRow, type Release, useApi } from "./api";
import { ChangeList } from "./ChangeList";
import { documented, type Guide } from "./guideRules";
import type { Coverage } from "./coverage";
import { groupRows, lifecycle, STAGE_TEXT, STAGES_IN_ORDER } from "./lifecycle";
import { useModules } from "./modules";
import { blockers, summarizeRelease, type Summary } from "./releaseRules";
import { Message, Status } from "./ui";

type Props = { selected?: string; refresh: number };

const Ready = ({ summary }: { summary: Summary }) =>
  summary.ready ? <Tag as="span" size="sm" type="green">ready</Tag> : null;

function Blockers({ summary }: { summary: Summary }) {
  const found = blockers(summary);
  if (!found.length) return <span className="muted">{summary.counts.total ? "Nothing is blocking." : "No requirements to build."}</span>;
  return (
    <span>
      {found.map((b, i) => (
        <span key={b.key}>{i > 0 && " · "}<a href={b.href} className={b.key === "failing" ? "bad" : ""}>{b.count} {b.label}</a></span>
      ))}
    </span>
  );
}

function ReleaseNotes({ release, refresh }: { release: string; refresh: number }) {
  const { data, error } = useApi<Change[]>(`${API}/documentation/release-notes/${encodeURIComponent(release)}`, refresh);
  if (!data) return <Message error={error} />;
  if (!data.length) return <p className="muted">No changes recorded.</p>;
  return <ChangeList changes={data} href={(code) => `#requirements/${code}`} />;
}

/** Each release and how far it is; with one chosen, what it holds and what stands in its way. */
export function Releases({ selected, refresh }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>(`${API}/releases`, refresh);
  const items = useApi<Item[]>(`${API}/requirements`, refresh);
  const progress = useApi<ProgressRow[]>(`${API}/implementations`, refresh);
  const coverage = useApi<Coverage>(`${API}/test-coverage`, refresh);
  const blocks = useApi<Link[]>(`${API}/requirements/links?relation=blocks`, refresh);
  const guide = useApi<Guide>(`${API}/docs`, refresh);

  const error = modules.error ?? releases.error ?? items.error ?? progress.error ?? coverage.error ?? blocks.error ?? guide.error;
  if (!modules.data || !releases.data || !items.data || !progress.data || !coverage.data || !blocks.data || !guide.data) {
    return <Message error={error} />;
  }
  const rows = lifecycle(items.data, progress.data, coverage.data);
  const written = documented(guide.data);
  const summaries = releases.data.map((r) => summarizeRelease(r, rows, items.data!, blocks.data!, written));
  if (!summaries.length) return <Message empty="No releases yet. They are created with release_save." />;

  if (!selected) {
    return (
      <table className="overview">
        <thead>
          <tr>
            <th>Release</th>
            {STAGES_IN_ORDER.map((stage) => <th key={stage}>{STAGE_TEXT[stage].title}</th>)}
            <th>Documented</th>
            <th>Blocking</th>
          </tr>
        </thead>
        <tbody>
          {summaries.map((s) => (
            <tr key={s.release.code}>
              <th scope="row">
                <a href={`#releases/${s.release.code}`}>{s.release.code} {s.release.name}</a>{" "}
                <span className="muted">{s.release.requirements}</span> <Ready summary={s} />
              </th>
              {STAGES_IN_ORDER.map((stage) => <td key={stage}>{s.counts[stage]}/{s.counts.total}</td>)}
              <td>{s.functions - s.undocumented.length}/{s.functions}</td>
              <td><Blockers summary={s} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    );
  }

  const summary = summaries.find((s) => s.release.code === selected);
  if (!summary) return <Message empty={`There is no release ${selected}.`} />;
  const scope = items.data.filter((i) => i.release === selected && i.status !== "dropped");
  const groups = groupRows(summary.rows, "module", modules.data, releases.data);
  return (
    <>
      <p><a href="#releases">All releases</a></p>
      <h2>{summary.release.code} {summary.release.name} <Ready summary={summary} /></h2>
      <div className="pipeline">
        {STAGES_IN_ORDER.map((stage, n) => (
          <div key={stage} className="pipeline__step">
            <Tile className={`stat pipeline__tile ${stage}`}>
              <div className="label">{STAGE_TEXT[stage].title}</div>
              <div className="value">{summary.counts[stage]}</div>
              <div className="note">of {summary.counts.total}</div>
            </Tile>
            {n < STAGES_IN_ORDER.length - 1 && <span className="pipeline__arrow" aria-hidden="true">→</span>}
          </div>
        ))}
      </div>
      <p><b>Blocking:</b> <Blockers summary={summary} /></p>
      {summary.undocumented.length > 0 && (
        <p>
          <b>Warning:</b> <a href="#guide?status=missing">{summary.undocumented.length} of {summary.functions} functions have no current guide page</a>
        </p>
      )}
      <p><a href={`#quality?release=${selected}`}>Coverage of this release</a> · <a href={`#specification?release=${selected}`}>Specification of this release</a></p>
      {summary.questions.length > 0 && (
        <>
          <h3>Open questions</h3>
          <ul>
            {summary.questions.map((q) => (
              <li key={q.code}>
                <a href={`#requirements/${q.code}`}>{q.code}</a> {q.title} <span className="muted">blocks {q.blocks.join(", ")}</span>
              </li>
            ))}
          </ul>
        </>
      )}
      <h3>Scope</h3>
      {scope.length === 0 ? <p className="muted">Nothing is planned for this release.</p> : (
        <Table size="sm" className="tree"><TableBody>
          {[...groups.map((g) => ({ name: g.name, key: g.key })), { name: "Business requirements", key: "business" }].flatMap((group) => {
            // A group counts what is under it; here each requirement is listed once, in its own module.
            const mine = group.key === "business"
              ? scope.filter((i) => i.type === "business_requirement")
              : scope.filter((i) => i.type !== "business_requirement" && (i.module ?? "SHARED") === group.key);
            if (!mine.length) return [];
            return [
              <TableRow key={group.key} className="folder"><TableCell>{group.name}</TableCell></TableRow>,
              ...mine.map((item) => {
                const row = summary.rows.find((r) => r.item.code === item.code);
                return (
                  <TableRow key={item.code}>
                    <TableCell style={{ paddingInlineStart: "2rem" }}>
                      <a href={`#requirements/${item.code}`}>{item.code}</a> {item.title} <Status value={item.status} />{" "}
                      {row && <Status value={row.progress} />}
                    </TableCell>
                  </TableRow>
                );
              }),
            ];
          })}
        </TableBody></Table>
      )}
      <h3>Release notes</h3>
      <ReleaseNotes release={selected} refresh={refresh} />
    </>
  );
}
