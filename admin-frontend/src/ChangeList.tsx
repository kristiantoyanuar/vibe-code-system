import { Table, TableBody, TableCell, TableRow } from "@carbon/react";
import { useState } from "react";
import type { Change } from "./api";
import { FileDiff } from "./FileDiff";
import { experienceChangeLabel } from "./RequirementExperience";
import { ComponentTreeSnapshot } from "./RequirementComponentTree";
import { when } from "./ui";

/** A link is named "FR-08 depends_on FR-07"; each code in it opens that requirement. */
function Name({ entry, href }: { entry: Change["entries"][number]; href: (code: string) => string }) {
  if (entry.entity === "item") return <a href={href(entry.code)}>{entry.code}</a>;
  if (entry.entity === "service") return <>service <a href={`#services/${entry.code}`}>{entry.code}</a></>;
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

/** Changes, newest first as given. Small ones are open. */
export function ChangeList({ changes, href }: { changes: Change[]; href: (code: string) => string }) {
  return (
    <ul className="changes">
      {changes.map((change) => (
        <li key={change.change}>
          <details open={change.entries.length <= 6}>
            <summary>
              <b>#{change.change}</b> {when(change.created_at)} · {change.reason}{" "}
              <span className="muted">({change.entries.length})</span>
            </summary>
            <Table size="sm">
              <TableBody>
                {change.entries.map((entry, n) => (
                  <TableRow key={n}>
                    <TableCell><Name entry={entry} href={href} /></TableCell>
                    <TableCell>{entry.field.startsWith("experience.")
                      ? experienceChangeLabel(entry.field) : entry.field.replace("_", " ")}</TableCell>
                    {entry.field === "experience.ui.componentTree" ? <TableCell>
                      <ComponentTreeSnapshot value={entry.old_value} label="Previous tree" />
                      <ComponentTreeSnapshot value={entry.new_value} label="Updated tree" />
                      {entry.new_value === null && <span className="muted">Tree cleared</span>}
                    </TableCell> : <TableCell className="text">
                      {entry.old_value !== null && <del>{entry.old_value}</del>}
                      {entry.old_value !== null && " → "}
                      {entry.new_value ?? <span className="muted">none</span>}
                      {entry.entry !== null && <Differences entry={entry.entry} />}
                    </TableCell>}
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </details>
        </li>
      ))}
    </ul>
  );
}
