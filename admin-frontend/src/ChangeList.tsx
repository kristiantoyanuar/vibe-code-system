import { Tag } from "@carbon/react";
import { ChevronDown, WarningAltFilled } from "@carbon/icons-react";
import { useEffect, useRef, useState } from "react";
import type { Change } from "./api";
import { at, byDay, byObject, lines, timeLabel, valueKind, words, type Action, type Touched as ObjectChange } from "./changeRules";
import { FileDiff } from "./FileDiff";
import { experienceChangeLabel } from "./RequirementExperience";
import { ComponentTreeSnapshot } from "./RequirementComponentTree";
import { Status, when } from "./ui";

/** A change that would show more lines than this starts closed, so one import does not fill the page. */
const OPEN = 6;
/** How many objects a closed change names. */
const NAMED = 4;

/** A link is named "FR-08 depends_on FR-07"; each code in it opens that requirement. */
function Name({ entry, href }: { entry: Change["entries"][number]; href: (code: string) => string }) {
  if (entry.entity === "item") return <a href={href(entry.code)}>{entry.code}</a>;
  if (entry.entity === "service") return <>service <a href={`#services/${entry.code}`}>{entry.code}</a></>;
  if (entry.entity === "document") return <>document <a href={`#documents/${entry.code}`}>{entry.code}</a></>;
  if (entry.entity === "doc") return <>guide page <a href={`#guide/${entry.code}`}>{entry.code}</a></>;
  if (entry.entity === "link") {
    const [from, relation, to] = entry.code.split(" ");
    return <><a href={href(from)}>{from}</a> {relation} <a href={href(to)}>{to}</a></>;
  }
  return <>{entry.entity} {entry.code}</>;
}

/** A file's changed lines, read only when asked for. */
function Differences({ entry }: { entry: number }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      {" "}
      <button className="link" onClick={() => setOpen(!open)}>{open ? "Hide changes" : "Show changes"}</button>
      {open && <FileDiff entry={entry} />}
    </>
  );
}

const ACTIONS: Record<Action, "green" | "blue" | "red"> = { created: "green", changed: "blue", removed: "red" };

type Entry = Change["entries"][number];

const PRIORITY = { must: "purple", should: "teal", could: "cyan", wont: "cool-gray" } as const;

const None = () => <span className="muted">none</span>;
const Arrow = () => <span className="change__arrow">→</span>;

/** A status, priority or release as a tag. */
function Value({ field, value }: { field: string; value: string | null }) {
  if (value === null) return <None />;
  if (field.endsWith("status")) return <Status value={value} />;
  const colour = field === "priority" ? PRIORITY[value as keyof typeof PRIORITY] : undefined;
  return <Tag as="span" size="sm" type={colour ?? "gray"}>{value}</Tag>;
}

/** Long text, three lines of it until more is asked for. */
function Text({ before, after }: { before: string | null; after: string | null }) {
  const box = useRef<HTMLDivElement>(null);
  const [open, setOpen] = useState(false);
  const [cut, setCut] = useState(false);
  // Watched, as a closed card has no height to measure until it is opened.
  useEffect(() => {
    const element = box.current;
    if (!element || open) return;
    const watch = new ResizeObserver(() => setCut(element.scrollHeight > element.clientHeight + 1));
    watch.observe(element);
    return () => watch.disconnect();
  }, [open, before, after]);
  return (
    <>
      <div ref={box} className={open ? "text" : "text change__clamp"}>
        {before !== null && after !== null
          ? words(before, after).map((part, n) =>
              part.kind === "del" ? <del key={n}>{part.text}</del> : part.kind === "add" ? <ins key={n}>{part.text}</ins> : part.text)
          : after ?? <del>{before}</del>}
      </div>
      {(cut || open) && <button className="link change__more" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? "Show less" : "Show more"}</button>}
    </>
  );
}

/** The old and new value of an entry, shown as its kind asks. A new thing has no old value to name. */
function Values({ entry, created }: { entry: Entry; created: boolean }) {
  const { field, old_value: before, new_value: after } = entry;
  const was = before !== null || !created;
  if (field === "experience.ui.componentTree") return (
    <>
      <ComponentTreeSnapshot value={before} label="Previous tree" />
      <ComponentTreeSnapshot value={after} label="Updated tree" />
      {after === null && <span className="muted">Tree cleared</span>}
    </>
  );
  switch (valueKind(entry)) {
    case "file":
      return <>
        <span className="muted">{before !== null && after !== null ? `${before.replace(/ lines$/, "")} → ${after}` : after ?? `${before} removed`}</span>{" "}
        <Differences entry={entry.entry!} />
      </>;
    case "tags":
      return <>{was && <><Value field={field} value={before} /><Arrow /></>}<Value field={field} value={after} /></>;
    case "flag":
      return after !== null
        ? <div className="change__flag"><WarningAltFilled /><span>Flagged: {after}</span></div>
        : <><span>Flag cleared</span>{before !== null && <> <del>{before}</del></>}</>;
    case "text":
      return <Text before={before} after={after} />;
    default: {
      const named = (value: string) => (field === "screen" ? <a href={`#screens/${value}`}>{value}</a> : value);
      return <div className="text">
        {was && <>{before === null ? <None /> : <del>{before}</del>}<Arrow /></>}
        {after === null ? <None /> : named(after)}
      </div>;
    }
  }
}

function Field({ entry, created }: { entry: Entry; created: boolean }) {
  const experience = entry.field.startsWith("experience.");
  const name = experience ? experienceChangeLabel(entry.field) : entry.field.replace("_", " ");
  // A file keeps its name as written; other names start with a capital.
  const file = entry.entry !== null && !experience;
  return (
    <div className="change__field">
      <div className={file ? "change__name change__name--file" : "change__name"}>{file ? entry.field : name[0].toUpperCase() + name.slice(1)}</div>
      <div className="change__value"><Values entry={entry} created={created} /></div>
    </div>
  );
}

/** One object in a change: what it is and what happened to it, then its fields. A new one's fields wait to be asked for. */
function ObjectCard({ object, href }: { object: ObjectChange<Change["entries"][number]>; href: (code: string) => string }) {
  const [open, setOpen] = useState(false);
  const { first, action, title, status, fields } = object;
  const hidden = action === "created" && fields.length > 0;
  return (
    <div className="change__object">
      <div className="change__heading">
        <span className="change__what"><Name entry={first} href={href} /></span>
        {title && <span className="change__title">{title}</span>}
        <Tag as="span" size="sm" type={ACTIONS[action]}>{action}</Tag>
        {status && <Status value={status} />}
      </div>
      {hidden && (
        <button className="link change__more" aria-expanded={open} onClick={() => setOpen(!open)}>
          {open ? "Hide fields" : `Show ${fields.length} ${fields.length === 1 ? "field" : "fields"}`}
        </button>
      )}
      {(!hidden || open) && fields.map((entry, n) => <Field key={n} entry={entry} created={action === "created"} />)}
    </div>
  );
}

/** The time now, renewed each minute so that "3 mins ago" stays true on an open page. */
function useNow() {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const timer = setInterval(() => setNow(new Date()), 60000);
    return () => clearInterval(timer);
  }, []);
  return now;
}

/** What a closed change touched: the first few objects by name, then how many more. */
function Touched({ entries, href }: { entries: Change["entries"]; href: (code: string) => string }) {
  const objects = [...new Map(entries.map((entry) => [`${entry.entity} ${entry.code}`, entry])).values()];
  return (
    <span className="change__touched">
      {objects.slice(0, NAMED).map((entry, n) => (
        <span key={n}>{n > 0 && ", "}<Name entry={entry} href={href} /></span>
      ))}
      {objects.length > NAMED && ` and ${objects.length - NAMED} more`}
    </span>
  );
}

/** Changes, newest first as given, a card each under the day they were made. Small ones are open. */
export function ChangeList({ changes, href }: { changes: Change[]; href: (code: string) => string }) {
  const now = useNow();
  return (
    <div className="changes">
      {byDay(changes, now).map(({ day, changes }) => (
        <section key={day}>
          <h3 className="changes__day">{day}</h3>
          {changes.map((change) => {
            const objects = byObject(change.entries);
            return (
              <details key={change.change} className="change" open={lines(objects) <= OPEN}>
                <summary>
                  <ChevronDown className="change__chevron" />
                  <span className="change__reason">{change.reason}</span>
                  <span className="change__meta">
                    <span title={when(change.created_at)}>{timeLabel(at(change.created_at), now)}</span>
                    <span>#{change.change}</span>
                    <span>{change.entries.length} {change.entries.length === 1 ? "entry" : "entries"}</span>
                  </span>
                  <Touched entries={change.entries} href={href} />
                </summary>
                <div className="change__body">
                  {objects.map((object) => (
                    <ObjectCard key={`${object.first.entity} ${object.first.code}`} object={object} href={href} />
                  ))}
                </div>
              </details>
            );
          })}
        </section>
      ))}
    </div>
  );
}
