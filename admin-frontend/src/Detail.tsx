import { Tab, TabList, TabPanel, TabPanels, Tabs } from "@carbon/react";
import { API, type Item, type ItemDetail, useApi } from "./api";
import { ChangeList } from "./ChangeList";
import { ImplementedBy } from "./Implementations";
import { LifecycleStrip } from "./LifecycleStrip";
import { pagesOf, type Guide } from "./guideRules";
import { ExperienceDetails } from "./RequirementExperience";
import type { Module } from "./modules";
import { Message, Status, TYPES, Warning } from "./ui";

type Link = ItemDetail["links"][number];
type Props = { code: string; refresh: number; href: (code: string) => string; items: Map<string, Item>; modules: Module[] };

/** Section titles for a link, by relation, for the end it points to and the end it comes from. */
const SECTIONS: [relation: string, end: "from" | "to", title: string][] = [
  ["depends_on", "from", "Depends on"],
  ["depends_on", "to", "Needed by"],
  ["refines", "from", "Business requirement"],
  ["refines", "to", "Functions"],
  ["constrains", "to", "Rules"],
  ["constrains", "from", "Constrains"],
  ["verifies", "to", "Acceptance criteria"],
  ["verifies", "from", "Verifies"],
  ["blocks", "to", "Questions"],
  ["blocks", "from", "Blocks"],
  ["can", "to", "Permissions"],
  ["cannot", "to", "Permissions"],
  ["can", "from", "Permissions"],
  ["cannot", "from", "Permissions"],
];

/** Where else a requirement is dealt with: its test cases, and the guide pages that explain it. */
function RelatedPages({ code, refresh }: { code: string; refresh: number }) {
  const { data } = useApi<Guide>(`${API}/docs`, refresh);
  return (
    <p>
      <a href={`#cases?code=${code}`}>Test cases</a>
      {data && pagesOf(data, code).map((page) => <span key={page.code}> · <a href={`#guide/${page.code}`}>Guide: {page.title}</a></span>)}
    </p>
  );
}

export function Detail({ code, refresh, href, items, modules }: Props) {
  const { data: item, error } = useApi<ItemDetail>(`${API}/requirements/${encodeURIComponent(code)}`, refresh);
  if (!item) return <Message error={error} />;

  const other = (link: Link) => (link.from === item.code ? link.to : link.from);
  const sections = new Map<string, Link[]>();
  const live = item.links.filter((link) => link.status !== "dropped");
  const dropped = item.links.filter((link) => link.status === "dropped");
  for (const [relation, end, title] of SECTIONS) {
    for (const link of live) {
      if (link.relation !== relation || (end === "from" ? link.from : link.to) !== item.code) continue;
      // An answered question no longer blocks anything.
      const answered = title === "Questions" && items.get(other(link))?.status === "agreed";
      const heading = title === "Questions" ? (answered ? "Answered questions" : "Open questions") : title;
      sections.set(heading, [...(sections.get(heading) ?? []), link]);
    }
  }

  const row = (link: Link) => (
    <li key={`${link.from} ${link.relation} ${link.to}`} className={link.status === "dropped" ? "dropped" : ""}>
      <a href={href(other(link))}>{other(link)}</a> {link.other_title}{" "}
      {link.relation === "cannot" && <b>cannot </b>}
      {link.status !== "agreed" && <Status value={link.status} />}
      {link.needs_review && <span title={link.review_reason}> ⚠ {link.review_reason}</span>}
      {link.condition && <div className="muted">{link.relation === "depends_on" ? "why" : "only if"}: {link.condition}</div>}
    </li>
  );

  const indirect = (chain: ItemDetail["needs"]) =>
    (chain ?? []).filter((entry) => !entry.direct).map((entry) => (
      <li key={entry.code}>
        <a href={href(entry.code)}>{entry.code}</a> {entry.title} <span className="muted">(indirect)</span>
      </li>
    ));

  const section = (title: string, extra: React.ReactNode[] = []) => {
    const links = sections.get(title) ?? [];
    if (!links.length && !extra.length) return null;
    return (
      <section key={title}>
        <h3>{title}</h3>
        <ul>{links.map(row)}{extra}</ul>
      </section>
    );
  };

  const dependsOn = item.needs !== undefined;
  const module = modules.find((m) => m.code === item.module)?.name ?? item.module;
  const titles = [...new Set(["Depends on", "Needed by", ...SECTIONS.map((s) => s[2]), "Open questions", "Answered questions"])]
    .filter((title) => title !== "Questions" && !(dependsOn && (title === "Depends on" || title === "Needed by")));

  const heading = (
    <>
      <h2>{item.code} {item.title}</h2>
      <p>
        {module && <>{module} · </>}
        {TYPES[item.type]} · version {item.version} · <Status value={item.status} />
        {item.priority && <> · {item.priority}</>}
        {item.release && <> · release {item.release}</>}
      </p>
    </>
  );
  const overview = (
    <>
      <LifecycleStrip item={item} refresh={refresh} />
      {item.type !== "role" && <RelatedPages code={item.code} refresh={refresh} />}
      {item.needs_review && <Warning title="Needs review:" text={item.review_reason} />}
      {item.warnings.map((warning) => <Warning key={warning} title={warning} />)}
      <p className="text requirement-detail__description">{item.description || <span className="muted">No description.</span>}</p>
    </>
  );
  const related = (linkTitles: string[]) => (
    <>
      {dependsOn && (
        <>
          {section("Depends on", indirect(item.needs)) ?? <><h3>Depends on</h3><p className="muted">Nothing.</p></>}
          {section("Needed by", indirect(item.needed_by)) ?? <><h3>Needed by</h3><p className="muted">Nothing.</p></>}
        </>
      )}
      {linkTitles.map((title) => section(title))}
      {dropped.length > 0 && (
        <details>
          <summary>Dropped links ({dropped.length})</summary>
          <ul>{dropped.map(row)}</ul>
        </details>
      )}
    </>
  );
  const timeline = (
    <>
      <h3>Timeline</h3>
      <ChangeList changes={item.timeline} href={href} />
    </>
  );

  if (item.type === "functional_requirement") {
    return (
      <div className="requirement-detail">
        <header className="requirement-detail__header">{heading}</header>
        <Tabs>
          <TabList className="requirement-detail__tabs" aria-label="Requirement sections" size="sm" scrollIntoView>
            <Tab>Overview</Tab>
            <Tab>UX</Tab>
            <Tab>UI</Tab>
            <Tab>Design</Tab>
            <Tab>Acceptance criteria</Tab>
            <Tab>Related</Tab>
            <Tab>Implementation</Tab>
            <Tab>History</Tab>
          </TabList>
          <div className="requirement-detail__panels">
            <TabPanels>
              <TabPanel>{overview}</TabPanel>
              <TabPanel><ExperienceDetails experience={item.experience} section="ux" /></TabPanel>
              <TabPanel><ExperienceDetails experience={item.experience} section="ui" /></TabPanel>
              <TabPanel><ExperienceDetails experience={item.experience} section="design" /></TabPanel>
              <TabPanel>{section("Acceptance criteria") ?? <p className="muted">No acceptance criteria recorded.</p>}</TabPanel>
              <TabPanel>{related(titles.filter((title) => title !== "Acceptance criteria"))}</TabPanel>
              <TabPanel><ImplementedBy code={item.code} refresh={refresh} /></TabPanel>
              <TabPanel>{timeline}</TabPanel>
            </TabPanels>
          </div>
        </Tabs>
      </div>
    );
  }

  return (
    <>
      {heading}
      {overview}
      {related(titles)}
      {item.type !== "role" && <ImplementedBy code={item.code} refresh={refresh} />}
      {timeline}
    </>
  );
}
