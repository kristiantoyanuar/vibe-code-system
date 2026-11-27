import { Fragment, useState } from "react";
import { type Item, type Link, useApi } from "./api";
import { ModuleSelect, useModules } from "./modules";
import { Message } from "./ui";

export function Permissions({ refresh }: { refresh: number }) {
  const [module, setModule] = useState("");
  const modules = useModules(refresh).data ?? [];
  const items = useApi<Item[]>("/api/requirements", refresh);
  const links = useApi<Link[]>("/api/requirements/links", refresh);
  if (!items.data || !links.data) return <Message error={items.error ?? links.error} />;

  const active = items.data
    .filter((item) => item.status !== "dropped")
    .sort((a, b) => a.code.localeCompare(b.code, undefined, { numeric: true }));
  const roles = active.filter((item) => item.type === "role");
  // A module includes the modules under it.
  const included = new Set(modules.filter((m) => m.code === module || m.parent === module).map((m) => m.code));
  const requirements = active.filter(
    (item) => item.type === "functional_requirement" &&
      (!module || (module === "SHARED" ? !item.module : included.has(item.module ?? ""))),
  );
  if (!roles.length) return <Message empty="Needs at least one role." />;

  // Rows are grouped by module, then business requirement.
  const groups = new Map<string, Item[]>();
  for (const requirement of requirements) {
    const parent = links.data.find((link) => link.from === requirement.code && link.relation === "refines" && link.status !== "dropped");
    const business = active.find((item) => item.code === parent?.to);
    const moduleName = modules.find((m) => m.code === requirement.module)?.name ?? "No module";
    const heading = `${moduleName} · ${business ? `${business.code} ${business.title}` : "No business requirement"}`;
    groups.set(heading, [...(groups.get(heading) ?? []), requirement]);
  }

  const permission = (role: string, requirement: string) =>
    links.data!.find(
      (link) => link.from === role && link.to === requirement && link.status !== "dropped" &&
        (link.relation === "can" || link.relation === "cannot"),
    );

  return (
    <>
      <div className="filters">
        <ModuleSelect modules={modules} value={module} onChange={setModule} />
        <span className="muted">{requirements.length} functional requirements</span>
      </div>
      <p className="muted">
        A role may do only what says "can". "Not decided" means nobody has said either way, so it is not allowed.
      </p>
      <div className="pane matrix-pane">
        <table className="matrix">
          <thead>
            <tr>
              <th>Functional requirement</th>
              {roles.map((role) => (
                <th key={role.code} title={role.title}><a href={`#requirements/${role.code}`}>{role.code}</a></th>
              ))}
            </tr>
          </thead>
          <tbody>
            {[...groups].sort(([, a], [, b]) => a[0].code.localeCompare(b[0].code, undefined, { numeric: true })).map(([heading, rows]) => (
              <Fragment key={heading}>
              <tr className="folder"><td colSpan={roles.length + 1}>{heading}</td></tr>
              {rows.map((requirement) => (
              <tr key={requirement.code}>
                <td><a href={`#requirements/${requirement.code}`}>{requirement.code}</a> {requirement.title}</td>
                {roles.map((role) => {
                  const link = permission(role.code, requirement.code);
                  return (
                    <td key={role.code} className={link?.relation ?? "undecided"}>
                      {link?.relation ?? "not decided"}
                      {link?.status === "draft" && <span className="muted"> (draft)</span>}
                      {link?.needs_review && <span title={link.review_reason}> ⚠</span>}
                      {link?.condition && <div className="muted">{link.condition}</div>}
                    </td>
                  );
                })}
              </tr>
              ))}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}
