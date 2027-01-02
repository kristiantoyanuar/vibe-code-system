import { Search, Select, SelectItem, Tag } from "@carbon/react";
import { useEffect, useState } from "react";
import { API, useApi } from "./api";
import { DiffLines } from "./FileDiff";
import { Markdown } from "./Markdown";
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

function Reader({ code, pages, refresh }: { code: string; pages: Map<string, Page>; refresh: number }) {
  const path = `${base}/page/${encodeURIComponent(code)}`;
  const [version, select] = useState(0);
  const latest = useApi<Revision>(path, refresh);
  const history = useApi<Page[]>(path + "/versions", refresh);
  const previous = useApi<Revision>(version ? path + "?version=" + version : null, refresh);
  const page = latest.data;
  if (!page) return <Message error={latest.error} />;
  const ancestors: Page[] = [];
  for (let p = page.parent; p && pages.has(p); p = pages.get(p)!.parent) ancestors.unshift(pages.get(p)!);
  const shown = version ? previous.data : page;
  return <article>
    <header>
      <nav aria-label="Breadcrumb">
        <a href="#documents">Documents</a>
        {ancestors.map(p => <span key={p.code}> / <a href={href(p.code)}>{p.title}</a></span>)}
      </nav>
      <h2>{page.title} {page.archived && <Tag>Archived</Tag>}</h2>
      <div className="workspace__meta">
        <span>v{page.version} · Updated {when(page.created_at)}</span>
        <details>
          <summary>Revision history</summary>
          <Select id="document-version" labelText="Compare with current" size="sm" value={version} onChange={e => select(Number(e.target.value))}>
            <SelectItem value={0} text={`Current · v${page.version}`} />
            {history.data?.filter(p => p.version < page.version).map(p =>
              <SelectItem key={p.version} value={p.version} text={`v${p.version} · ${when(p.created_at)} · ${p.reason}`} />)}
          </Select>
          {shown && <p>v{shown.version} · {shown.reason}</p>}
          {history.error && <Message error={history.error} />}
        </details>
      </div>
    </header>
    {!shown ? <Message error={previous.error} /> : <>
      {version > 0 && <>
        <h3>Changes from v{version} to v{page.version}</h3>
        <DiffLines before={snapshot(shown)} after={snapshot(page)} />
        <h3>{shown.title} · v{version}</h3>
      </>}
      <Markdown title={shown.title} text={shown.body} documents={new Set(pages.keys())} />
    </>}
  </article>;
}

export function Workspace({ selected, refresh }: { selected?: string; refresh: number }) {
  const { data, error } = useApi<Page[]>(base, refresh);
  const [query, setQuery] = useState("");
  const [term, setTerm] = useState("");
  useEffect(() => {
    const timer = setTimeout(() => setTerm(query.trim()), 200);
    return () => clearTimeout(timer);
  }, [query]);
  const results = useApi<Match[]>(term ? `${base}/search?text=${encodeURIComponent(term)}` : null, refresh);
  if (!data) return <Message error={error} />;
  const pages = new Map(data.map(p => [p.code, p]));
  const children = new Map<string | null, Page[]>();
  for (const p of data) {
    if (!children.has(p.parent)) children.set(p.parent, []);
    children.get(p.parent)!.push(p);
  }
  const code = selected || children.get(null)?.[0]?.code;
  const expanded = new Set<string>();
  for (let p = code && pages.get(code)?.parent; p; p = pages.get(p)?.parent) expanded.add(p);
  function tree(parent: string | null): React.ReactNode {
    return <ul className="workspace__tree">{children.get(parent)?.map(p => {
      const link = <a href={href(p.code)} aria-current={code === p.code ? "page" : undefined}>{p.title}</a>;
      return <li key={p.code}>{children.has(p.code)
        ? <details open={expanded.has(p.code)}><summary>{link}</summary>{tree(p.code)}</details>
        : link}</li>;
    })}</ul>;
  }
  return <div className="workspace">
    <nav aria-label="Document tree">
      <Search labelText="Search documents" placeholder="Search documents" value={query}
        onChange={e => setQuery(e.target.value)} onClear={() => setQuery("")} />
      {!term ? tree(null) : !results.data ? <Message error={results.error} /> :
        !results.data.length ? <Message empty="No matching documents." /> :
        <ul className="workspace__matches">{results.data.map(m => <li key={m.code}>
          <a href={href(m.code)} onClick={() => setQuery("")}>{m.path} · v{m.version}</a>
          <p className="muted">{m.excerpt}</p>
        </li>)}</ul>}
    </nav>
    {code ? <Reader key={code} code={code} pages={pages} refresh={refresh} /> :
      <Message empty="No documents yet. Create a page with document_save through MCP." />}
  </div>;
}
