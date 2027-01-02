import { Select, SelectItem, Table, TableBody, TableCell, TableRow, Tag } from "@carbon/react";
import { API, useApi } from "./api";
import type { Guide, GuidePage } from "./guideRules";
import { Markdown } from "./Markdown";
import { useModules } from "./modules";
import { Toolbar } from "./Toolbar";
import { Message, when } from "./ui";

type Props = { selected?: string; params: URLSearchParams; refresh: number };

const State = ({ page }: { page: GuidePage }) => (
  <Tag as="span" size="sm" type={page.status === "current" ? "green" : "warm-gray"}>{page.status}</Tag>
);

const Links = ({ codes }: { codes: string[] }) => (
  <>{codes.map((code, i) => <span key={code}>{i > 0 && ", "}<a href={`#requirements/${code}`}>{code}</a></span>)}</>
);

function PageView({ code, refresh }: { code: string; refresh: number }) {
  const { data, error } = useApi<GuidePage & { body: string }>(`${API}/docs/${encodeURIComponent(code)}`, refresh);
  if (!data) return <Message error={error} />;
  return (
    <article>
      <h2>{data.title} <State page={data} /></h2>
      <p className="muted">
        Version {data.version}, {when(data.updated_at)}. Explains <Links codes={Object.keys(data.requirements)} />.
      </p>
      {data.changed.length > 0 && <p className="message">Changed since this was written: <Links codes={data.changed} /></p>}
      <Markdown title={data.title} text={data.body} />
    </article>
  );
}

/** The guide for the people who use the application: written through MCP, shown here with what is missing or old. */
export function UserGuide({ selected, params, refresh }: Props) {
  const modules = useModules(refresh);
  const guide = useApi<Guide>(`${API}/docs`, refresh);
  const status = params.get("status") ?? "";
  const set = (value: string) => (location.hash = `#guide${selected ? `/${selected}` : ""}${value ? `?status=${value}` : ""}`);
  if (!guide.data || !modules.data) return <Message error={guide.error ?? modules.error} />;

  const names = new Map(modules.data.map((m) => [m.code, m.name]));
  const pages = guide.data.pages.filter((p) => !status || p.status === status);
  const groups = [...new Set(pages.map((p) => p.module ?? ""))].sort();
  const open = selected ?? pages[0]?.code;

  return (
    <>
      <Toolbar>
        <Select id="guide-status" size="sm" labelText="Show" hideLabel value={status} onChange={(e) => set(e.target.value)}>
          <SelectItem value="" text="All pages" />
          <SelectItem value="current" text="Current" />
          <SelectItem value="out of date" text="Out of date" />
          <SelectItem value="missing" text={`Missing (${guide.data.missing.length})`} />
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
        <div className="doc">
          <nav className="doc__contents" aria-label="Pages">
            {groups.map((group) => (
              <div key={group}>
                <b>{group ? names.get(group) ?? group : "General"}</b>
                {pages.filter((p) => (p.module ?? "") === group).map((p) => (
                  <div key={p.code} style={{ paddingInlineStart: "1rem" }}>
                    <a href={`#guide/${p.code}${status ? `?status=${status}` : ""}`} aria-current={p.code === open ? "page" : undefined}>{p.title}</a>
                    {p.status !== "current" && <span className="muted"> · out of date</span>}
                  </div>
                ))}
              </div>
            ))}
          </nav>
          <div className="doc__body">{open && <PageView key={open} code={open} refresh={refresh} />}</div>
        </div>
      )}
    </>
  );
}
