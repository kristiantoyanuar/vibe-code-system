import { Tag } from "@carbon/react";
import { useRef, useState } from "react";
import { API, useApi } from "./api";
import { Markdown } from "./Markdown";
import { SectionList, SectionPanel, useSectionLinks, useSections } from "./OnThisPage";
import { PageFrame } from "./PageTree";
import { Comparison, RevisionHistory } from "./Revisions";
import { above, type TreeNode } from "./treeRules";
import { Message, when } from "./ui";

type Page = {
  code: string; title: string; version: number; parent: string | null;
  position: number; archived: boolean; created_at: string; reason: string;
};
type Revision = Page & { body: string };
type Match = Pick<Page, "code" | "version"> & { path: string; excerpt: string };
const base = `${API}/documents`;
const href = (code: string) => `#documents/${code}`;

function snapshot(page: Revision) {
  return [page.title, `Parent: ${page.parent ?? "Root"}`, `Position: ${page.position}`,
    page.archived ? "Archived" : "Active", "", page.body].join("\n");
}

function Reader({ code, at, pages, refresh }: { code: string; at: string | null; pages: Map<string, Page>; refresh: number }) {
  const path = `${base}/page/${encodeURIComponent(code)}`;
  const [version, select] = useState(0);
  const latest = useApi<Revision>(path, refresh);
  const history = useApi<Page[]>(path + "/versions", refresh);
  const previous = useApi<Revision>(version ? path + "?version=" + version : null, refresh);
  const page = latest.data;
  const shown = version ? previous.data : page;
  const root = useRef<HTMLElement>(null);
  const { sections, current } = useSections(root, shown?.body);
  const links = useSectionLinks(root, href(code), at, !!page);
  if (!page) return <Message error={latest.error} />;
  const ancestors = above(pages, code);
  const list = sections.length > 1 && <SectionList sections={sections} current={current} address={links.address} choose={links.go} />;
  return <div className="reader"><article ref={root}>
    <header>
      <nav aria-label="Breadcrumb">
        <a href="#documents">Documents</a>
        {ancestors.map(p => <span key={p.code}> / <a href={href(p.code)}>{p.title}</a></span>)}
      </nav>
      <h2>{page.title} {page.archived && <Tag>Archived</Tag>}</h2>
      <div className="workspace__meta">
        <span>v{page.version} · Updated {when(page.created_at)}</span>
        <RevisionHistory id="document-version" current={page.version} versions={history.data} value={version} onChange={select}
          shown={shown} error={history.error} />
      </div>
    </header>
    {list && <details className="reader__folded"><summary>On this page</summary>{list}</details>}
    {!shown ? <Message error={previous.error} /> : <>
      {version > 0 && <Comparison from={version} to={page.version} before={snapshot(shown)} after={snapshot(page)} title={shown.title} />}
      <Markdown title={shown.title} text={shown.body} documents={new Set(pages.keys())} sections={links} />
    </>}
  </article>
  {list && <SectionPanel sections={sections} current={current} address={links.address} choose={links.go} />}
  </div>;
}

export function Workspace({ selected, at, refresh }: { selected?: string; at: string | null; refresh: number }) {
  const { data, error } = useApi<Page[]>(base, refresh);
  if (!data) return <Message error={error} />;

  const pages = new Map(data.map(p => [p.code, p]));
  const children = new Map<string | null, Page[]>();
  for (const p of data) {
    if (!children.has(p.parent)) children.set(p.parent, []);
    children.get(p.parent)!.push(p);
  }
  const nodes = (parent: string | null): TreeNode[] => (children.get(parent) ?? []).map(p =>
    ({ key: p.code, title: p.title, href: href(p.code), children: nodes(p.code) }));
  const code = selected || children.get(null)?.[0]?.code;

  return <PageFrame selected={code} nodes={nodes(null)} store="admin.documents" label="Pages" name="Document tree" search="Search documents"
    find={term => `${base}/search?text=${encodeURIComponent(term)}`}
    found={answer => (answer as Match[]).map(m => ({ key: m.code, href: href(m.code), label: `${m.path} · v${m.version}`, excerpt: m.excerpt }))}
    nothing="No matching documents." refresh={refresh}>
    {code ? <Reader key={code} code={code} at={at} pages={pages} refresh={refresh} /> :
      <Message empty="No documents yet. Create a page with document_save through MCP." />}
  </PageFrame>;
}
