import { Select, SelectItem, Table, TableBody, TableCell, TableRow, Tag } from "@carbon/react";
import { useRef, useState } from "react";
import { API, useApi } from "./api";
import { guideTree, modulePath, snapshot, translationGap, type Guide, type GuidePage, type GuideVersion, type Language } from "./guideRules";
import { Markdown } from "./Markdown";
import { useModules, type Module } from "./modules";
import { SectionList, SectionPanel, useSectionLinks, useSections } from "./OnThisPage";
import { PageFrame } from "./PageTree";
import { Comparison, RevisionHistory } from "./Revisions";
import { Toolbar } from "./Toolbar";
import { Message, when } from "./ui";

type Props = { selected?: string; params: URLSearchParams; refresh: number };
type Match = { code: string; title: string; module: string | null; version: number; excerpt: string };
// The language being read, kept in this browser so that links between pages stay in it.
const LANGUAGE = "admin.guide.language";

const State = ({ page }: { page: GuidePage }) => (
  <Tag as="span" size="sm" type={page.status === "current" ? "green" : "warm-gray"}>{page.status}</Tag>
);

const Links = ({ codes }: { codes: string[] }) => (
  <>{codes.map((code, i) => <span key={code}>{i > 0 && ", "}<a href={`#requirements/${code}`}>{code}</a></span>)}</>
);

type ReaderProps = {
  page: GuidePage; href: string; at: string | null; modules: Module[]; codes: ReadonlySet<string>; refresh: number;
  /** The translation to read; none for the main language. */
  language?: Language;
};

function Reader({ page, href, at, modules, codes, refresh, language }: ReaderProps) {
  const path = `${API}/docs/${encodeURIComponent(page.code)}`;
  // A page that has no translation is shown in the main language, and says so.
  const translated = language && page.translations[language.code] ? `language=${language.code}` : "";
  const [version, select] = useState(0);
  const { data, error } = useApi<GuidePage & GuideVersion>(translated ? `${path}?${translated}` : path, refresh);
  const history = useApi<GuideVersion[]>(`${path}/versions${translated && `?${translated}`}`, refresh);
  const previous = useApi<GuideVersion>(version ? `${path}?version=${version}${translated && `&${translated}`}` : null, refresh);
  const shown = version ? previous.data : data;
  const root = useRef<HTMLElement>(null);
  const { sections, current } = useSections(root, shown?.body);
  const links = useSectionLinks(root, href, at, !!data);
  if (!data) return <Message error={error} />;
  const list = sections.length > 1 && <SectionList sections={sections} current={current} address={links.address} choose={links.go} />;
  return <div className="reader"><article ref={root} lang={translated ? language!.code : undefined}>
    <header>
      <nav aria-label="Breadcrumb">
        <a href="#guide">User guide</a>
        {modulePath(modules, data.module).map((name, i) => <span key={i}> / {name}</span>)}
      </nav>
      <h2>{data.title} <State page={data} /> {translationGap(page, language?.code) &&
        <Tag as="span" size="sm" type="warm-gray">{translationGap(page, language?.code)}</Tag>}</h2>
      <div className="workspace__meta">
        <span>v{data.version} · Updated {when(data.created_at)} · Explains <Links codes={Object.keys(data.requirements)} /></span>
        <RevisionHistory id="guide-version" current={data.version} versions={history.data} value={version} onChange={select}
          shown={shown} error={history.error} />
      </div>
    </header>
    {data.changed.length > 0 && <p className="message">Changed since this was written: <Links codes={data.changed} /></p>}
    {language && !translated && <p className="message">Not translated into {language.name} yet. This is the main text.</p>}
    {list && <details className="reader__folded"><summary>On this page</summary>{list}</details>}
    {!shown ? <Message error={previous.error} /> : <>
      {version > 0 && <Comparison from={version} to={data.version} before={snapshot(shown)} after={snapshot(data)} title={shown.title} />}
      <Markdown title={shown.title} text={shown.body} documents={codes} sections={links} base="#guide" />
    </>}
  </article>
  {list && <SectionPanel sections={sections} current={current} address={links.address} choose={links.go} />}
  </div>;
}

/** The guide for the people who use the application: written through MCP, shown here with what is missing or old. */
export function UserGuide({ selected, params, refresh }: Props) {
  const modules = useModules(refresh);
  const guide = useApi<Guide>(`${API}/docs`, refresh);
  const status = params.get("status") ?? "";
  const [kept, keep] = useState(() => params.get("lang") ?? localStorage.getItem(LANGUAGE) ?? "");
  const set = (value: string) => (location.hash = `#guide${selected ? `/${selected}` : ""}${value ? `?status=${value}` : ""}`);
  if (!guide.data || !modules.data) return <Message error={guide.error ?? modules.error} />;

  const all = modules.data;
  // The translation being read; none for the main language.
  const language = guide.data.languages.find((l) => l.code === kept && !l.main);
  const read = (code: string) => {
    keep(code);
    localStorage.setItem(LANGUAGE, code);
    if (status === "translation") set("");
  };
  const pages = guide.data.pages.filter((p) =>
    !status || (status === "translation" ? !!translationGap(p, language?.code) : p.status === status));
  const href = (code: string) => `#guide/${code}${status ? `?status=${status}` : ""}`;
  const nodes = guideTree(pages, all, href, language?.code);
  // The first page of the tree, as it reads from the top.
  let first = nodes[0];
  while (first?.children.length) first = first.children[0];
  const open = selected ?? first?.key;
  const chosen = guide.data.pages.find((p) => p.code === open);

  return (
    <>
      <Toolbar>
        <Select id="guide-status" size="sm" labelText="Show" hideLabel value={status} onChange={(e) => set(e.target.value)}>
          <SelectItem value="" text="All pages" />
          <SelectItem value="current" text="Current" />
          <SelectItem value="out of date" text="Out of date" />
          <SelectItem value="missing" text={`Missing (${guide.data.missing.length})`} />
          {language && <SelectItem value="translation" text="Translation needed" />}
        </Select>
        <Select id="guide-language" className="select--language" size="sm" labelText="Language" hideLabel value={language?.code ?? ""} onChange={(e) => read(e.target.value)}>
          {guide.data.languages.map((l) => <SelectItem key={l.code} value={l.main ? "" : l.code} text={l.name} />)}
        </Select>
      </Toolbar>
      {status === "missing" ? (
        !guide.data.missing.length ? <Message empty="Every agreed function has a page." /> : (
          <Table size="sm"><TableBody>
            {guide.data.missing.map((m) => (
              <TableRow key={m.code}><TableCell><a href={`#requirements/${m.code}`}>{m.code}</a> {m.title}</TableCell></TableRow>
            ))}
          </TableBody></Table>
        )
      ) : !pages.length ? (
        <Message empty={status ? "Nothing matches." : "No guide pages yet. They are written with doc_save."} />
      ) : (
        <PageFrame selected={open} nodes={nodes} store="admin.guide" label="Pages" name="Guide tree" search="Search the guide"
          find={(term) => `${API}/docs?text=${encodeURIComponent(term)}${language ? `&language=${language.code}` : ""}`}
          found={(answer) => (answer as Match[]).map((m) => ({
            key: m.code,
            href: href(m.code),
            label: `${[...modulePath(all, m.module), m.title].join(" / ")} · v${m.version}`,
            excerpt: m.excerpt,
          }))}
          nothing="No matching pages." refresh={refresh}>
          {chosen ? <Reader key={`${chosen.code}:${language?.code}`} page={chosen} language={language} href={href(chosen.code)}
            at={params.get("at")} modules={all} codes={new Set(guide.data.pages.map((p) => p.code))} refresh={refresh} /> :
            <Message empty="No such page." />}
        </PageFrame>
      )}
    </>
  );
}
