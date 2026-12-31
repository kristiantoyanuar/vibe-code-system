import { Button, Checkbox, Select, SelectItem } from "@carbon/react";
import { Printer } from "@carbon/icons-react";
import { API, type Release, useApi } from "./api";
import { ModuleSelect, useModules } from "./modules";
import { ExperienceDetails } from "./RequirementExperience";
import { buildSpecification, numbered, type Entry, type SpecData, type SpecItem } from "./specificationRules";
import { Toolbar } from "./Toolbar";
import { Message, Status, TYPES } from "./ui";

type Props = { params: URLSearchParams; refresh: number };

/** Scrolls without touching the address, which names the page and its filters. */
export const jump = (id: string) => (e: React.MouseEvent) => {
  e.preventDefault();
  document.getElementById(id)?.scrollIntoView({ block: "start" });
};

const Text = ({ item }: { item: SpecItem }) => (item.description?.trim() ? <p className="text">{item.description}</p> : null);

const Ref = ({ item }: { item: SpecItem }) => (
  <>
    <a href={`#requirements/${item.code}`}>{item.code}</a> {item.title}
    {item.status !== "agreed" && <> <Status value={item.status} /></>}
  </>
);

function Attached({ title, items }: { title: string; items: SpecItem[] }) {
  if (!items.length) return null;
  return (
    <>
      <h4>{title}</h4>
      <ul>
        {items.map((i) => (
          <li key={i.code}><Ref item={i} /><Text item={i} /></li>
        ))}
      </ul>
    </>
  );
}

function Requirement({ number, depth, entry }: { number: string; depth: number; entry: Entry }) {
  const { item } = entry;
  const notes = item.experience;
  return (
    <article id={`spec-${item.code}`} className={depth ? "doc__item doc__item--child" : "doc__item"}>
      <h3>
        {number} <a href={`#requirements/${item.code}`}>{item.code}</a> {item.title}{" "}
        <Status value={item.status} />
      </h3>
      <p className="muted">
        {TYPES[item.type]} · v{item.version}
        {item.priority && ` · ${item.priority}`}
        {item.release && ` · ${item.release}`}
      </p>
      <Text item={item} />
      {entry.gaps.map((gap) => <p key={gap} className="doc__gap">{gap}</p>)}
      <Attached title="Rules" items={entry.rules} />
      <Attached title="Acceptance criteria" items={entry.criteria} />
      {entry.who.length > 0 && (
        <>
          <h4>Who</h4>
          <ul>
            {entry.who.map((w) => (
              <li key={`${w.role.code}-${w.relation}`}>
                {w.role.title} <span className="muted">({w.role.code})</span> {w.relation}
                {w.condition && ` when ${w.condition}`}
              </li>
            ))}
          </ul>
        </>
      )}
      {entry.needs.length > 0 && <p>Depends on {entry.needs.join(", ")}</p>}
      {notes && (
        <div className="doc__notes">
          {item.experienceStatus !== "agreed" && <p className="muted">These notes are a draft.</p>}
          {(["ux", "ui", "design"] as const).map((section) =>
            notes[section] && Object.keys(notes[section]).length ? <ExperienceDetails key={section} experience={notes} section={section} /> : null,
          )}
        </div>
      )}
    </article>
  );
}

/** The requirements as one document, built from what is recorded now. The browser prints it or saves it as PDF. */
export function Specification({ params, refresh }: Props) {
  const modules = useModules(refresh);
  const releases = useApi<Release[]>(`${API}/releases`, refresh);
  const data = useApi<SpecData>(`${API}/documentation/specification`, refresh);

  const set = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    location.hash = `#specification${next.size ? `?${next}` : ""}`;
  };
  const error = data.error ?? modules.error ?? releases.error;
  if (!data.data || !modules.data || !releases.data) return <Message error={error} />;

  const sections = buildSpecification(data.data, modules.data, {
    module: params.get("module") ?? "",
    release: params.get("release") ?? "",
    drafts: params.get("drafts") === "true",
  });

  return (
    <>
      <Toolbar>
        <ModuleSelect modules={modules.data} value={params.get("module") ?? ""} onChange={(code) => set("module", code)} />
        <Select id="spec-release" size="sm" labelText="Release" hideLabel value={params.get("release") ?? ""}
          onChange={(e) => set("release", e.target.value)}>
          <SelectItem value="" text="Releases" />
          {releases.data.map((r) => <SelectItem key={r.code} value={r.code} text={`${r.code} ${r.name}`} />)}
          <SelectItem value="none" text="no release" />
        </Select>
        <Checkbox id="spec-drafts" labelText="Include drafts" checked={params.get("drafts") === "true"}
          onChange={(_, { checked }) => set("drafts", checked ? "true" : "")} />
        <span className="grow">
          <Button kind="ghost" size="sm" renderIcon={Printer} onClick={() => print()}>Print</Button>
        </span>
      </Toolbar>
      {!sections.length ? (
        <Message empty={params.get("drafts") === "true" ? "Nothing matches." : "Nothing agreed matches. Include drafts to see them."} />
      ) : (
        <div className="doc">
          <nav className="doc__contents" aria-label="Contents">
            {sections.map((section) => (
              <div key={section.code} style={{ paddingInlineStart: `${section.depth}rem` }}>
                <a href={`#spec-m-${section.code}`} onClick={jump(`spec-m-${section.code}`)}>{section.number} {section.title}</a>
                {numbered(section).map(({ entry, depth }) => (
                  <div key={entry.item.code} style={{ paddingInlineStart: `${1 + depth}rem` }}>
                    <a href={`#spec-${entry.item.code}`} onClick={jump(`spec-${entry.item.code}`)}>{entry.item.code}</a>
                  </div>
                ))}
              </div>
            ))}
          </nav>
          <div className="doc__body">
            {sections.map((section) => (
              <section key={section.code} id={`spec-m-${section.code}`}>
                <h2>{section.number} {section.title}</h2>
                {numbered(section).map(({ number: n, depth, entry }) => <Requirement key={entry.item.code} number={n} depth={depth} entry={entry} />)}
              </section>
            ))}
          </div>
        </div>
      )}
    </>
  );
}
