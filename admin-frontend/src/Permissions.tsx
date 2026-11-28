import { Fragment } from "react";
import { type Item, type Link, useApi } from "./api";
import { ModuleSelect, useModules } from "./modules";
import { Message } from "./ui";

type Props = { selected?: string; params: URLSearchParams; refresh: number };

/** How many other roles a row names before it only counts them. */
const NAMED = 2;

const byCode = (a: { code: string }, b: { code: string }) => a.code.localeCompare(b.code, undefined, { numeric: true });

/** One role at a time: what it may do, by module, and who else may do the same. */
export function Permissions({ selected, params, refresh }: Props) {
  const modules = useModules(refresh).data ?? [];
  const items = useApi<Item[]>("/api/requirements", refresh);
  const links = useApi<Link[]>("/api/requirements/links", refresh);
  if (!items.data || !links.data) return <Message error={items.error ?? links.error} />;

  const active = items.data.filter((item) => item.status !== "dropped").sort(byCode);
  const roles = active.filter((item) => item.type === "role").sort((a, b) => a.title.localeCompare(b.title));
  const functional = active.filter((item) => item.type === "functional_requirement");
  if (!roles.length) return <Message empty="Needs at least one role." />;
  const role = roles.find((r) => r.code === selected) ?? roles[0];

  // Role code and requirement code to the link between them.
  const decided = new Map<string, Link>();
  const business = new Map<string, string>();
  for (const link of links.data) {
    if (link.status === "dropped") continue;
    if (link.relation === "can" || link.relation === "cannot") decided.set(`${link.from} ${link.to}`, link);
    if (link.relation === "refines" && !business.has(link.from)) business.set(link.from, link.to);
  }
  const permission = (from: string, to: string) => decided.get(`${from} ${to}`);
  const allowed = (code: string) => functional.filter((f) => permission(code, f.code)?.relation === "can");

  const module = params.get("module") ?? "";
  const everything = params.get("all") === "true";
  const text = (params.get("text") ?? "").trim().toLowerCase();

  const set = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(changes).forEach(([key, value]) => (value ? next.set(key, value) : next.delete(key)));
    history.replaceState(null, "", `#permissions/${role.code}?${next}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };

  // A module includes the modules under it.
  const included = new Set(modules.filter((m) => m.code === module || m.parent === module).map((m) => m.code));
  const inModule = functional.filter(
    (f) => !module || (module === "SHARED" ? !f.module : included.has(f.module ?? "")),
  );
  const shown = inModule.filter(
    (f) => (everything || permission(role.code, f.code)?.relation === "can") &&
      (!text || `${f.code} ${f.title}`.toLowerCase().includes(text)),
  );

  const moduleName = (code: string | null) => modules.find((m) => m.code === code)?.name ?? "No module";
  const businessName = (code: string) => {
    const item = active.find((i) => i.code === business.get(code));
    return item ? `${item.code} ${item.title}` : "No business requirement";
  };
  // Module, then business requirement, then the functional requirements.
  const groups = new Map<string | null, Map<string, Item[]>>();
  for (const requirement of shown) {
    const inside = groups.get(requirement.module) ?? new Map<string, Item[]>();
    const heading = businessName(requirement.code);
    inside.set(heading, [...(inside.get(heading) ?? []), requirement]);
    groups.set(requirement.module, inside);
  }

  const can = allowed(role.code);
  const drafts = can.filter((f) => permission(role.code, f.code)?.status === "draft").length;

  return (
    <>
      <p className="muted">
        A role may do only what says "can". "Not decided" means nobody has said either way, so it is not allowed.
      </p>
      <div className="split permissions">
        <div className="pane">
          <table>
            <thead>
              <tr><th>Role</th><th className="count" title="Functional requirements the role can do">Can</th></tr>
            </thead>
            <tbody>
              {roles.map((r) => (
                <tr key={r.code} className={r.code === role.code ? "selected" : ""}
                  onClick={() => (location.hash = `#permissions/${r.code}?${params}`)}>
                  <td><a href={`#permissions/${r.code}?${params}`} aria-current={r.code === role.code}>{r.title}</a></td>
                  <td className="count">{allowed(r.code).length}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>

        <div className="pane detail">
          <div className="filters">
            <h2>{role.title}</h2>
            <a href={`#requirements/${role.code}`}>{role.code}</a>
            <span className="muted">{can.length} can{drafts > 0 && ` (${drafts} draft)`}</span>
          </div>
          <div className="filters">
            <ModuleSelect modules={modules} value={module} onChange={(code) => set({ module: code })} />
            <label>
              <input type="checkbox" checked={!everything} onChange={(e) => set({ all: e.target.checked ? "" : "true" })} />
              {" "}Only what it can
            </label>
            <input type="search" placeholder="Search" aria-label="Search" value={params.get("text") ?? ""}
              onChange={(e) => set({ text: e.target.value })} />
            <span className="muted">{shown.length} of {inModule.length} shown</span>
          </div>

          {!shown.length ? (
            <p className="muted">{everything ? "No functional requirement matches." : "Nothing here that this role can do."}</p>
          ) : (
            <table className="grants">
              <thead>
                <tr><th>Functional requirement</th><th>{role.title}</th><th>Others who can</th></tr>
              </thead>
              <tbody>
                {[...groups].sort(([a], [b]) => moduleName(a).localeCompare(moduleName(b))).map(([code, inside]) => {
                  const whole = functional.filter((f) => f.module === code);
                  const granted = whole.filter((f) => permission(role.code, f.code)?.relation === "can").length;
                  return (
                    <Fragment key={code ?? ""}>
                      <tr className="folder">
                        <td colSpan={3}>{moduleName(code)} <span className="muted">· can do {granted} of {whole.length}</span></td>
                      </tr>
                      {[...inside].sort(([a], [b]) => a.localeCompare(b, undefined, { numeric: true })).map(([heading, rows]) => (
                        <Fragment key={heading}>
                          <tr className="group"><td colSpan={3}>{heading}</td></tr>
                          {rows.map((requirement) => {
                            const link = permission(role.code, requirement.code);
                            const others = roles.filter(
                              (r) => r.code !== role.code && permission(r.code, requirement.code)?.relation === "can",
                            );
                            return (
                              <tr key={requirement.code}>
                                <td><a href={`#requirements/${requirement.code}`}>{requirement.code}</a> {requirement.title}</td>
                                <td className={link?.relation ?? "undecided"}>
                                  {link?.relation ?? "not decided"}
                                  {link?.status === "draft" && <span className="muted"> (draft)</span>}
                                  {link?.needs_review && <span className="flag" title={link.review_reason}> ⚠</span>}
                                  {link?.condition && <div className="muted">{link.condition}</div>}
                                </td>
                                <td title={others.map((r) => r.title).join(", ")}>
                                  {others.slice(0, NAMED).map((r) => (
                                    <a key={r.code} className="tag" href={`#permissions/${r.code}?${params}`}>{r.title}</a>
                                  ))}
                                  {others.length > NAMED && <span className="muted">+{others.length - NAMED}</span>}
                                  {!others.length && <span className="muted">none</span>}
                                </td>
                              </tr>
                            );
                          })}
                        </Fragment>
                      ))}
                    </Fragment>
                  );
                })}
              </tbody>
            </table>
          )}
        </div>
      </div>
    </>
  );
}
